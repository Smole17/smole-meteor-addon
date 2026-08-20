package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.client.Minecraft;
import net.minecraft.client.KeyMapping;
import net.minecraft.core.BlockPos;
import ru.smole.addon.feature.superminer.*;
import ru.smole.addon.mixin.IKeyBindingAccessor;
import ru.smole.addon.mixin.IMinecraftClientAccessor;

/**
 * The attack key: when it goes down and when it comes up.
 *
 * <p>Timing stays vanilla's — the key is held down and vanilla accumulates the
 * break progress. Both surviving modes press it the same way; only Hold's
 * periodic re-press (see {@code hold-reset}) is mode-specific.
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

    private final Minecraft mc = Minecraft.getInstance();
    private final MinerSettings cfg;
    private final BlockScanner scanner;

    public boolean attackKeyPressed = false;
    /**
     * Vanilla refuses to progress ANY break this tick (a screen or overlay is
     * open, or a {@code Minecraft.attackCooldown} is pending), so every
     * press site must hold the key up. Sampled once per tick, before any path
     * that can press the key.
     */
    public boolean attackLatched = false;

    private int holdResetTimer = 0;
    private boolean isInResetPause = false;
    private int resetPauseTicks = 0;

    public BreakDriver(MinerSettings cfg, BlockScanner scanner) {
        this.cfg = cfg;
        this.scanner = scanner;
    }

    public void reset() {
        attackKeyPressed = false;
        attackLatched = false;
        holdResetTimer = 0;
        isInResetPause = false;
        resetPauseTicks = 0;
    }

    /**
     * Sample the vanilla attack-cooldown latch. Must run once per tick BEFORE any
     * path that can press the attack key.
     */
    public void sampleLatch() {
        attackLatched = AttackLatchPolicy.mustReleaseAttack(
            ((IMinecraftClientAccessor) mc).getAttackCooldown(),
            mc.gui.screen() != null || mc.gui.overlay() != null);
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
    }

    /** Whether the block under the crosshair right now is one we're allowed to
     *  mine (present in the scanned, filtered mine set). */
    private boolean crosshairOnWantedBlock() {
        BlockPos cb = scanner.getCrosshairBlock();
        return cb != null && scanner.wantedAt(cb);
    }

    public void hold(boolean shouldHold) {
        if (mc.player == null || mc.level == null) return;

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
            mc.options.keyAttack.setDown(true);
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

    public void setAttackKeyPressed(boolean pressed) {
        KeyMapping keyAttack = mc.options.keyAttack;
        if (pressed) {
            if (!keyAttack.isDown()) {
                IKeyBindingAccessor accessor = (IKeyBindingAccessor) keyAttack;
                accessor.setTimesPressed(accessor.getTimesPressed() + 1);
            }
            keyAttack.setDown(true);
        } else {
            keyAttack.setDown(false);
        }
    }
}
