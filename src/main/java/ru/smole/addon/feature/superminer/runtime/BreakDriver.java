package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.util.math.BlockPos;
import ru.smole.addon.feature.superminer.*;
import ru.smole.addon.mixin.IKeyBindingAccessor;
import ru.smole.addon.mixin.IMinecraftClientAccessor;

import java.util.Random;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * The attack key: when it goes down, when it comes up, and when a tap is
 * registered instead.
 *
 * <p>Timing stays vanilla's. HOLD keeps the key down and lets vanilla accumulate
 * break progress; TAP registers a single {@code doAttack} for instant blocks;
 * WAIT lifts the key during a reaction delay, an inter-block pause, or while
 * waiting to land.
 *
 * <p><b>Two gates gate every press site, and both were bugs before they were
 * gates.</b> The whitelist gate refuses to hold on a block that is not in the
 * mine set — vanilla breaks whatever the crosshair rests on, and the humanised
 * head grazes neighbours mid-sweep, so a Whitelist user would otherwise break
 * the wrong block. The {@linkplain #attackLatched latch} refuses to hold while
 * vanilla will not progress ANY break this tick: a key held through that window
 * leaves vanilla's 10000-tick {@code attackCooldown} stamp uncleared and kills
 * block breaking for ~500 seconds while the sweep keeps gliding the head across
 * the face. See {@link AttackLatchPolicy}.
 */
public final class BreakDriver {

    /** Ticks a single tap "settles" before it may re-tap — matches vanilla's
     *  post-break cooldown. */
    private static final int TAP_SETTLE_TICKS = 5;
    private static final int REACTION_DELAY_TICKS = 3;      // humanised delay before the first swing
    private static final int INTER_BLOCK_PAUSE_TICKS = 4;   // ...and between blocks
    private static final int MAX_AIRBORNE_WAIT_TICKS = 12;  // give up waiting to land

    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final MinerSettings cfg;
    private final BlockScanner scanner;
    /** The block the miner has committed to, owned by the state machine. */
    private final Supplier<BlockPos> target;
    /** Whether the crosshair has actually arrived on that block. */
    private final BooleanSupplier crosshairOnTarget;

    public boolean attackKeyPressed = false;
    /**
     * Vanilla refuses to progress ANY break this tick (a screen or overlay is
     * open, or a {@code MinecraftClient.attackCooldown} is pending), so every
     * press site must hold the key up. Sampled once per tick, before any path
     * that can press the key.
     */
    public boolean attackLatched = false;

    private int holdResetTimer = 0;
    private boolean isInResetPause = false;
    private int resetPauseTicks = 0;

    private final BreakCadenceController cadence = new BreakCadenceController(new Random());
    private int tapCooldown = 0;
    private long breakTargetId = BreakCadenceController.NO_TARGET;
    private Block breakTargetType = null;

    public BreakDriver(MinerSettings cfg, BlockScanner scanner,
                       Supplier<BlockPos> target, BooleanSupplier crosshairOnTarget) {
        this.cfg = cfg;
        this.scanner = scanner;
        this.target = target;
        this.crosshairOnTarget = crosshairOnTarget;
    }

    public void reset() {
        attackKeyPressed = false;
        attackLatched = false;
        holdResetTimer = 0;
        isInResetPause = false;
        resetPauseTicks = 0;
        tapCooldown = 0;
        breakTargetId = BreakCadenceController.NO_TARGET;
        breakTargetType = null;
    }

    /**
     * Sample the vanilla attack-cooldown latch. Must run once per tick BEFORE any
     * path that can press the attack key.
     */
    public void sampleLatch() {
        attackLatched = AttackLatchPolicy.mustReleaseAttack(
            ((IMinecraftClientAccessor) mc).getAttackCooldown(),
            mc.currentScreen != null || mc.getOverlay() != null);
    }

    /** Run down the tap settle window. */
    public void tickCooldowns() {
        if (tapCooldown > 0) tapCooldown--;
    }

    /** Forget the in-flight break: a new target is a new cadence. */
    public void resetCadence() {
        cadence.reset();
        tapCooldown = 0;
        breakTargetId = BreakCadenceController.NO_TARGET;
        breakTargetType = null;
    }

    /** Let the key up and forget everything about the break in progress. Used on
     *  every exit from MINING, so no hold survives into a state that must not
     *  be visible on the wire. */
    public void releaseAndReset() {
        setAttackKeyPressed(false);
        attackKeyPressed = false;
        holdResetTimer = 0;
        isInResetPause = false;
        resetPauseTicks = 0;
        resetCadence();
    }

    /** Whether the block under the crosshair right now is one we're allowed to
     *  mine (present in the scanned, filtered mine set). */
    private boolean crosshairOnWantedBlock() {
        BlockPos cb = scanner.getCrosshairBlock();
        return cb != null && scanner.wantedAt(cb);
    }

    public void hold(boolean shouldHold) {
        if (mc.player == null || mc.world == null) return;

        // Never break a block that isn't in the mine list. Releasing here only
        // happens while the crosshair is OFF a wanted block, so it never resets
        // vanilla progress on a real target.
        if (shouldHold && !crosshairOnWantedBlock()) {
            shouldHold = false;
        }

        // Vanilla will not progress a break this tick no matter what the key says
        // (see AttackLatchPolicy); holding it through that window is what leaves the
        // latch stamped, so let it up instead.
        if (shouldHold && attackLatched) {
            shouldHold = false;
        }

        if (shouldHold) {
            // Handle hold reset
            if (cfg.holdReset.get() && cfg.mineMode.get() == MineMode.Hold) {
                holdResetTimer++;
                int resetIntervalTicks = (int) (cfg.holdResetInterval.get() * 20);

                if (isInResetPause) {
                    resetPauseTicks++;
                    if (resetPauseTicks >= 2) {
                        isInResetPause = false;
                        resetPauseTicks = 0;
                        setAttackKeyPressed(true);
                        attackKeyPressed = true;
                    }
                    return;
                }

                if (holdResetTimer >= resetIntervalTicks) {
                    holdResetTimer = 0;
                    isInResetPause = true;
                    setAttackKeyPressed(false);
                    attackKeyPressed = false;
                    return;
                }
            }

            // AutoClicker-style hold: drive the vanilla attack key down every
            // tick and let vanilla's own continuous block-breaking handle it —
            // as the crosshair sweeps, vanilla breaks whatever block it lands
            // on and grazes neighbours. No timesPressed bump: that fires an
            // extra doAttack swing per press which reads as a discrete click on
            // a server; a purely held key is a clean hold, not a peck.
            mc.options.attackKey.setPressed(true);
            attackKeyPressed = true;
        } else {
            if (attackKeyPressed) {
                setAttackKeyPressed(false);
                attackKeyPressed = false;
            }
            holdResetTimer = 0;
            isInResetPause = false;
            resetPauseTicks = 0;
        }
    }

    /**
     * Adaptive break: classify the committed target, ask the cadence controller
     * what a human would do this tick, and drive the key primitives.
     */
    public void tickAdaptive() {
        BlockPos targetBlock = target.get();

        // Did the block we were breaking last tick disappear (break) this tick?
        boolean blockJustBroke = false;
        if (breakTargetId != BreakCadenceController.NO_TARGET) {
            BlockPos prev = BlockPos.fromLong(breakTargetId);
            Block nowType = mc.world.getBlockState(prev).getBlock();
            if (nowType != breakTargetType) blockJustBroke = true;
        }

        long targetId = targetBlock != null
            ? targetBlock.asLong() : BreakCadenceController.NO_TARGET;

        boolean onGround = mc.player.isOnGround();
        BreakTier tier = BreakTier.MULTI_TICK;
        if (targetBlock != null) {
            BlockState ts = mc.world.getBlockState(targetBlock);
            float delta = ts.calcBlockBreakingDelta(mc.player, mc.world, targetBlock);
            tier = BreakTiming.classify(delta, onGround).tier();
        }

        BreakCadenceController.Config breakCfg = new BreakCadenceController.Config(
            cfg.humanize.get(), 0, REACTION_DELAY_TICKS, 0, INTER_BLOCK_PAUSE_TICKS,
            TAP_SETTLE_TICKS, MAX_AIRBORNE_WAIT_TICKS);

        // Airborne mining stays a last resort: we never force it here. The
        // controller's own max-airborne-wait timeout is the "eventually mine in
        // the air" fallback when the player cannot get back on the ground.
        boolean allowAirborneBreak = false;

        BreakAction action = cadence.tick(breakCfg, targetId, tier, onGround,
            allowAirborneBreak, blockJustBroke, crosshairOnTarget.getAsBoolean());
        switch (action) {
            case HOLD -> hold(true);
            case WAIT -> hold(false);
            case TAP -> tapOnce(targetBlock);
        }

        // Remember the current target's identity for next-tick break detection.
        if (targetBlock != null) {
            breakTargetId = targetBlock.asLong();
            breakTargetType = mc.world.getBlockState(targetBlock).getBlock();
        } else {
            breakTargetId = BreakCadenceController.NO_TARGET;
            breakTargetType = null;
        }
    }

    /**
     * Register exactly one left-click (one {@code doAttack}) at the target,
     * self-guarded by the tap cooldown so calling it every tick still yields at
     * most one human-paced tap per settle window. Does not hold the key, so no
     * release bookkeeping is needed.
     */
    public void tapOnce(BlockPos pos) {
        if (pos == null || mc.player == null || mc.world == null) return;
        if (tapCooldown > 0) return;
        // vanilla's doAttack early-returns while attackCooldown > 0, so a tap here
        // would be swallowed AND burn the settle window — wait it out instead.
        if (attackLatched) return;
        // A tap registers a click on whatever the crosshair hits — only allow it
        // when that block is one we want (same guard as the hold path).
        if (!crosshairOnWantedBlock()) return;
        KeyBinding attackKey = mc.options.attackKey;
        IKeyBindingAccessor accessor = (IKeyBindingAccessor) attackKey;
        accessor.setTimesPressed(accessor.getTimesPressed() + 1);
        tapCooldown = TAP_SETTLE_TICKS;
    }

    public void setAttackKeyPressed(boolean pressed) {
        KeyBinding attackKey = mc.options.attackKey;
        if (pressed) {
            if (!attackKey.isPressed()) {
                IKeyBindingAccessor accessor = (IKeyBindingAccessor) attackKey;
                accessor.setTimesPressed(accessor.getTimesPressed() + 1);
            }
            attackKey.setPressed(true);
        } else {
            attackKey.setPressed(false);
        }
    }
}
