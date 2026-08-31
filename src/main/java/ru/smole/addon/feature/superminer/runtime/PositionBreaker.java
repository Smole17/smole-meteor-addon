package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import ru.smole.addon.feature.superminer.AimCommitPolicy;
import ru.smole.addon.feature.superminer.AimFrame;
import ru.smole.addon.feature.superminer.ScreenAimPolicy;
import ru.smole.addon.feature.superminer.BreakAimConePolicy;
import ru.smole.addon.feature.superminer.BreakFacePolicy;
import ru.smole.addon.feature.superminer.BreakSettlePolicy;
import ru.smole.addon.feature.superminer.BreakRateLimiter;
import ru.smole.addon.feature.superminer.FastBreakCooldownPolicy;
import ru.smole.addon.feature.superminer.PositionBreakPolicy;
import ru.smole.addon.mixin.IMultiPlayerGameModeAccessor;

import java.util.function.Consumer;

public final class PositionBreaker {

    private final Minecraft mc = Minecraft.getInstance();
    private final MinerSettings cfg;
    private final BlockScanner scanner;
    private final MinerExclusions exclusions;
    private final MinerDiagnostics diag;

    private final BreakRateLimiter rate;

    private final Consumer<BlockPos> onBroke;

    public PositionBreaker(MinerSettings cfg, BlockScanner scanner, MinerExclusions exclusions,
                           MinerDiagnostics diag, BreakRateLimiter rate,
                           Consumer<BlockPos> onBroke) {
        this.cfg = cfg;
        this.scanner = scanner;
        this.exclusions = exclusions;
        this.diag = diag;
        this.rate = rate;
        this.onBroke = onBroke;
    }

    private boolean live = false;

    /**
     * The break this tick decided on, held until the rotation packet has gone out.
     *
     * <p>A single slot, not a list: one breaker per tick means at most one named break per
     * tick, and a queue that could hold two would be a queue that could send two.
     */
    private BlockPos queuedPos = null;

    // Were settings; frozen at the values they shipped with and were measured at. All four
    // narrow the aperture a named break may fire through, and none of them is a taste: they
    // are the shapes a server-side check reads as "the head was not on the block".
    /** How far off-axis the target may sit and still be plausibly under the crosshair. */
    private static final double BREAK_AIM_CONE_DEG = 28.0;
    /** Screen margin, in half-FOV units, the target must sit inside. 0 disables the test. */
    private static final double BREAK_AIM_SCREEN_MARGIN = 1.0;
    /** Degrees per tick of head travel above which the head outruns its own break. */
    private static final double BREAK_AIM_SETTLE_DEG_PER_TICK = 2.0;
    /** Stand-off after a vanilla grind finishes, in ms, before a named break may follow. */
    private static final int FAST_BREAK_STANDOFF_MS = 300;

    private int prevDestroyDelay = 0;
    private double prevViewX, prevViewY, prevViewZ;
    private boolean prevViewValid = false;
    private long lastGrindFinishMs = FastBreakCooldownPolicy.NEVER;

    public void reset() {
        live = true;
        prevDestroyDelay = 0;
        prevViewValid = false;
        queuedPos = null;
        lastGrindFinishMs = MinerClock.nowMs();
    }

    public void shutdown() {
        live = false;
        queuedPos = null;
    }

    /**
     * Whether the named break takes this tick.
     *
     * <p>Returns rather than sends, and takes no vanilla facts, because the caller needs this
     * answer BEFORE it sets the vanilla attack key — see {@code BreakerArbiterPolicy}.
     */
    public boolean offer(BlockPos target, boolean targetWanted, boolean breakPaused,
                         boolean attackLatched) {
        if (!cfg.packetBreak.get()) return false;
        if (mc.player == null || mc.level == null || mc.gameMode == null) return false;

        int destroyDelay = ((IMultiPlayerGameModeAccessor) mc.gameMode).getDestroyDelay();
        if (FastBreakCooldownPolicy.grindFinished(prevDestroyDelay, destroyDelay)) {
            lastGrindFinishMs = MinerClock.nowMs();
        }
        prevDestroyDelay = destroyDelay;
        boolean grindCooling =
            FastBreakCooldownPolicy.cooling(MinerClock.nowMs(), lastGrindFinishMs,
                FAST_BREAK_STANDOFF_MS);

        boolean wanted = targetWanted
            && (target == null || !exclusions.stuckExcluded(target.asLong()));
        boolean inReach = target != null && scanner.visibleAimPoint(target) != null;
        boolean oneShot = oneShot(target);
        boolean grinding = mc.gameMode.isDestroying();
        boolean rateSpent = !rate.allowed(BreakRateLimiter.tickOf(MinerClock.nowMs()));

        PositionBreakPolicy.Facts facts = new PositionBreakPolicy.Facts(
            target == null ? PositionBreakPolicy.NO_POS : target.asLong(),
            wanted, inReach, oneShot, breakPaused, attackLatched, grinding, grindCooling,
            true);

        if (cfg.diagnostics.get() && target == null) diag.pbNoTarget++;

        if (cfg.diagnostics.get() && target != null) {
            if (!wanted) diag.pbSkipWanted++;
            if (!inReach) diag.pbSkipReach++;
            if (!oneShot) {
                diag.pbSkipGrindBlock++;
                diag.gbTypes.merge(shortId(mc.level.getBlockState(target).getBlock()
                        .asItem().toString()) + "/" + heldShortId(), 1, Integer::sum);
            }
            if (grinding) diag.pbSkipGrindInFlight++;
            if (grindCooling) diag.pbSkipCooling++;
            if (rateSpent) diag.pbSkipRate++;
        }

        if (PositionBreakPolicy.breakAt(facts) == PositionBreakPolicy.NO_POS) return false;
        if (rateSpent) return false;

        if (scanner.visibleAimPoint(target) == null) return false;

        queuedPos = target;
        if (cfg.diagnostics.get()) diag.pbQueued++;
        return true;
    }

    /**
     * Send the break this tick queued, now that the rotation packet has left.
     *
     * <p>Called from {@code SendMovementPacketsEvent.Post}, which Meteor posts at the TAIL of
     * the method that ships {@code ServerboundMovePlayerPacket}. Before this split the dig
     * packet went out on {@code TickEvent.Pre} — ahead of the rotation — so the server judged
     * every named break against the previous tick's angle.
     *
     * <p>The aim gates live here rather than in {@code offer} for the same reason: the angle
     * they measure is now the angle that was actually sent, so the check and the thing being
     * checked are the same. A target that clears eligibility but fails the aim leaves the tick
     * empty, because vanilla has already stood down — {@code pbQueued} against {@code pbFired}
     * is what that costs.
     */
    public void drain() {
        BlockPos target = queuedPos;
        queuedPos = null;
        if (!live) return;
        if (!cfg.packetBreak.get()) return;
        if (mc.player == null || mc.level == null || mc.gameMode == null) return;

        // headTravel() reports the angle moved since its OWN last call, not a fixed-period
        // rate — so it must run every tick this method is live, target or not. Skipping it on
        // a tick with no candidate (walking, grinding, nothing queued) folds that gap into the
        // next call's delta, and an inflated degPerTick makes BreakSettlePolicy.outrunsHead
        // MORE permissive right when the aim is least likely to be settled. Keep this above
        // the target check.
        double headDegPerTick = headTravel();

        if (target == null) return;
        if (scanner.visibleAimPoint(target) == null) return;

        double offAxis = offAxisDeg(target);
        boolean inCone = BreakAimConePolicy.withinCone(offAxis, BREAK_AIM_CONE_DEG)
            && onScreen(target);
        boolean outruns = BreakSettlePolicy.outrunsHead(
            offAxis, headDegPerTick, BREAK_AIM_SETTLE_DEG_PER_TICK);
        if (cfg.diagnostics.get()) {
            bucketOffAxis(offAxis);
            if (!inCone) diag.pbSkipCone++;
            else if (outruns) diag.pbSkipSettle++;
        }
        if (!inCone || outruns) return;

        Direction face = faceOf(target);
        if (cfg.diagnostics.get()) diag.pbFired++;
        send(target, face);
    }

    private Direction faceOf(BlockPos pos) {
        Vec3 eye = mc.player.getEyePosition();
        Vec3 centre = Vec3.atCenterOf(pos);
        int idx = BreakFacePolicy.face(
            eye.x - centre.x, eye.y - centre.y, eye.z - centre.z, scanner.exposedFaces(pos));
        return Direction.values()[idx];
    }

    private static String shortId(String id) {
        int colon = id.indexOf(':');
        return colon >= 0 ? id.substring(colon + 1) : id;
    }

    private String heldShortId() {
        if (mc.player == null) return "?";
        return shortId(BuiltInRegistries.ITEM
            .getKey(mc.player.getMainHandItem().getItem()).toString());
    }

    /**
     * Whether a named break at this position lands in the tick it is sent.
     *
     * <p>Two ways that can be true and the tool's is only the first. Where the client can
     * take the block itself in one tick, it will. Where the SERVER takes it off the start
     * packet — which is what {@link BreakGrantWatch} learns from the breaks — a named break
     * lands just as well, and refusing on the tool's word alone is what kept {@code pb 0/0}
     * on a mine running at 6.5 BPS with a fifth of its ticks spent aimed at nothing.
     */
    private boolean oneShot(BlockPos pos) {
        if (pos == null || mc.level == null || mc.player == null) return false;
        BlockState state = mc.level.getBlockState(pos);
        if (state.isAir()) return false;
        if (state.getDestroyProgress(mc.player, mc.player.level(), pos) >= 1.0f) return true;
        return AimCommitPolicy.crossable(scanner.grantedBreakTicks(
            scanner.evalAt(mc.player.blockPosition(), pos)));
    }

    private boolean onScreen(BlockPos pos) {
        if (mc.player == null || mc.options == null) return true;
        double margin = BREAK_AIM_SCREEN_MARGIN;
        if (margin <= 0) return true;
        Vec3 eye = mc.player.getEyePosition();
        double aspect = 16.0 / 9.0;
        if (mc.getWindow() != null && mc.getWindow().getHeight() > 0) {
            aspect = mc.getWindow().getWidth() / (double) mc.getWindow().getHeight();
        }
        return ScreenAimPolicy.onScreen(
            ServerAim.yaw(mc.player.getYRot()), ServerAim.pitch(mc.player.getXRot()),
            pos.getX() + 0.5 - eye.x, pos.getY() + 0.5 - eye.y, pos.getZ() + 0.5 - eye.z,
            mc.options.fov().get(), aspect, margin);
    }

    private void bucketOffAxis(double off) {
        int i = off < 35 ? 0 : off < 60 ? 1 : off < 90 ? 2 : 3;
        diag.coneBuckets[i]++;
    }

    /**
     * Where the head points as the SERVER has been told, not as the camera sits.
     *
     * <p>{@code mc.player.getViewVector} is the camera, and in Silent nothing writes the
     * player — so it answers for the human. Both gates below decide whether a named break
     * is plausible, which is a question about the published aim and nothing else.
     */
    private AimFrame.View aimView() {
        return AimFrame.viewVector(
            ServerAim.yaw(mc.player.getYRot()), ServerAim.pitch(mc.player.getXRot()));
    }

    private double offAxisDeg(BlockPos pos) {
        if (pos == null || mc.player == null) return 180.0;
        Vec3 aim = scanner.visibleAimPoint(pos);
        if (aim == null) return 180.0;
        Vec3 eye = mc.player.getEyePosition();
        AimFrame.View view = aimView();
        return BreakAimConePolicy.offAxisDeg(view.x(), view.y(), view.z(),
            aim.x - eye.x, aim.y - eye.y, aim.z - eye.z);
    }

    private double headTravel() {
        if (mc.player == null) return 0;
        AimFrame.View view = aimView();
        double moved = prevViewValid
            ? BreakAimConePolicy.offAxisDeg(prevViewX, prevViewY, prevViewZ,
                                            view.x(), view.y(), view.z())
            : 0;
        prevViewX = view.x(); prevViewY = view.y(); prevViewZ = view.z();
        prevViewValid = true;
        return moved;
    }

    private void send(BlockPos pos, Direction face) {
        if (!live) return;
        if (mc.player == null || mc.level == null || mc.gameMode == null) return;
        if (mc.level.getBlockState(pos).isAir()) return;

        mc.gameMode.startDestroyBlock(pos, face);
        mc.player.swing(InteractionHand.MAIN_HAND);

        if (mc.level.getBlockState(pos).isAir()) {
            if (cfg.diagnostics.get()) diag.pbLanded++;
            onBroke.accept(pos);
        } else if (cfg.diagnostics.get()) {
            diag.pbMisjudged++;
        }
    }
}
