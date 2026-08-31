package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.world.level.ClipContext;
import meteordevelopment.meteorclient.utils.player.Rotations;
import ru.smole.addon.feature.superminer.*;
import ru.smole.addon.pathfinder.WalkMath;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

public final class HeadDriver {

    private static final float SWEEP_WOBBLE_DEG = 3.0f;
    private static final float SWEEP_JITTER_DEG = 0.6f;
    /** Was a setting. Degrees per tick the head turns when it is not sweeping. */
    private static final float ROTATION_SPEED_DEG = 25.0f;

    public static final float SWEEP_EXCURSION_DEG = SWEEP_WOBBLE_DEG + SWEEP_JITTER_DEG;
    private static final float HEAD_SMOOTHING_MS = 40f;
    private static final float SMALL_TURN_SNAP_DEG = 30f;
    public static final int TRANSITION_BASE_MS = 150;
    private static final int TRANSITION_RANDOM_MS = 120;
    private static final float CURVE_AMOUNT = 1.0f;
    private static final long SMALL_TURN_SNAP_MS = 40;
    private static final double WOBBLE_YAW_W = 7.4;
    private static final double WOBBLE_PITCH_W = 5.7;
    private static final float WALK_HUMANIZE_AMP = 1.8f;
    private static final float WALK_HUMANIZE_FREQ = 0.45f;
    private static final float WALK_TURN_MULTIPLIER = 1.5f;
    private static final float SLEW_SPEED_HEADROOM = 1.5f;
    private static final float SLEW_MIN_CEILING = 600f;
    private static final float SETTLE_COMPOSITE_MAX_DEG = 180f;

    public interface Pace {
        MinerState state();
        float sweepStepSpeed();
    }

    private final Minecraft mc = Minecraft.getInstance();
    private final MinerSettings cfg;
    private final BlockScanner scanner;
    private final MinerDiagnostics diag;
    private Pace pace;

    public float serverYaw, serverPitch;

    public float aimTremorScale = 1f;
    private float lastMiningYaw, lastMiningPitch;
    private float sentYaw, sentPitch;

    public long lastSweepFrameMs = Long.MIN_VALUE;
    private final RotationJitter rotJitter = new RotationJitter(new Random());
    private long lastJitterFrameMs = Long.MIN_VALUE;
    private long lastRotFrameMs = Long.MIN_VALUE;

    public RotationController rot;
    public EaseRotation miningRot;
    private final RotationSlew slew = new RotationSlew();

    private boolean cameraOwned = false;
    private final Random rotRandom = new Random();

    public boolean driveRotation = false;
    public float rotTargetYaw, rotTargetPitch;

    /** No chain: the generation a cleared path carries, and one no live chain can hold. */
    private static final int NO_CHAIN_GEN = Integer.MIN_VALUE;
    private int sweepPathGen = NO_CHAIN_GEN;
    private float[] sweepPathYaw, sweepPathPitch;
    private int sweepPathLen = 0;
    private int sweepPathIndex = 0;
    public float clampMaxPitch = 90f;
    public float clampMinPitch = -90f;

    private boolean gazeHolding = false;
    private float gazeYaw, gazePitch;
    private double gazeEyeY;

    /**
     * The eased retarget in flight, if any — see {@link SweepRetargetPolicy}.
     *
     * <p>Held as a window on the clock rather than as a distance walked, because the aim
     * point MOVES while the stroke runs: the eye travels with the body, so the block's yaw
     * and pitch are re-derived every tick. A profile that integrated position would drift
     * against that; a profile that only shapes SPEED cannot, and when its window closes the
     * constant rate takes over and closes whatever the geometry moved out from under it.
     */
    private long strokeStartMs = Long.MIN_VALUE;
    private long strokeEndMs = Long.MIN_VALUE;
    private float strokeCruise = 0f;
    private float strokeEntryPhase = 0f;

    public float aimRefYaw, aimRefPitch;
    public boolean aimRefValid = false;
    public double aimRefX, aimRefZ;

    public HeadDriver(MinerSettings cfg, BlockScanner scanner, MinerDiagnostics diag) {
        this.cfg = cfg;
        this.scanner = scanner;
        this.diag = diag;
    }

    public void setPace(Pace pace) {
        this.pace = pace;
    }

    public void reset() {
        rot = new RotationController();
        miningRot = new EaseRotation();
        driveRotation = false;
        cameraOwned = false;
        aimRefValid = false;
        gazeHolding = false;
        clearRetarget();
        rotJitter.reset();
        lastJitterFrameMs = Long.MIN_VALUE;
        if (mc.player != null) {
            serverYaw = mc.player.getYRot();
            serverPitch = mc.player.getXRot();
            lastMiningYaw = serverYaw;
            lastMiningPitch = serverPitch;
            rot.sync(serverYaw, serverPitch);
            slew.reset();
            lastRotFrameMs = Long.MIN_VALUE;
        }
    }

    private float mouseQuantum() {
        return mc.options == null || mc.options.smoothCamera ? 0f
            : GcdQuantizer.quantum(mc.options.sensitivity().get());
    }

    public void restoreOnDeactivate() {
        // Also called from SuperMiner.onDeactivate() right after this method returns.
        // release() only clears a flag, so the double call is deliberate and
        // idempotent, not an ordering dependency — do not "deduplicate" it away.
        ServerAim.release();
        if (cfg.silent()) {
            cameraOwned = false;
            return;
        }
        if (cfg.rotate.get() && mc.player != null && cameraOwned
                && AimSafety.restorable(mc.player.getYRot(), mc.player.getXRot(),
                                        lastMiningYaw, lastMiningPitch, AimSafety.RESTORE_MAX_DEG)) {
            float gcd = mouseQuantum();
            mc.player.setYRot(GcdQuantizer.quantise(mc.player.getYRot(),
                SweepAimController.continuousYaw(mc.player.getYRot(), lastMiningYaw), gcd));
            mc.player.setXRot(GcdQuantizer.quantise(mc.player.getXRot(),
                AimSafety.sanitizePitch(lastMiningPitch, mc.player.getXRot()), gcd));
            mc.player.setOldRot();
        }
        cameraOwned = false;
    }

    /** Clear the path. */
    public void setSweepPath(float[] yaws, float[] pitches) {
        setSweepPath(yaws, pitches, NO_CHAIN_GEN);
    }

    /**
     * Hand the sweep the chain to walk, or clear it.
     *
     * <p>Called once a TICK while the glide is integrated once a FRAME, so the index is
     * what carries the walk across the frames of a tick. It used to be zeroed on every
     * call, which is right only while the pool empties as the head crosses it: on a mine
     * the tool one-shots the blocks break, the chain is rebuilt from a fresh origin and
     * waypoint 0 is where the head already is. The moment nothing breaks — a face the tool
     * grinds, a withheld break gate — the SAME run is re-handed every tick and zeroing
     * drags the head back to the origin and sweeps it forward again, twenty times a second,
     * while vanilla's destroyProgress is reset on every boundary it crosses.
     *
     * <p>So the caller stamps a GENERATION, bumped only when the run's blocks change
     * ({@code MinerStateMachine#adoptChain}). Same generation, same walk: the angles are
     * refreshed — the eye moves, so the aim points do — and the index is left where it got
     * to. Once the run is walked out the head rests on its endpoint, which is what a block
     * being ground out needs and what {@code Hold} was being used for instead.
     */
    public void setSweepPath(float[] yaws, float[] pitches, int generation) {
        int n = (yaws == null || pitches == null) ? 0 : Math.min(yaws.length, pitches.length);
        if (n < 2) {
            sweepPathLen = 0;
            sweepPathIndex = 0;
            sweepPathGen = NO_CHAIN_GEN;
            return;
        }
        if (sweepPathYaw == null || sweepPathYaw.length != n) {
            sweepPathYaw = new float[n];
            sweepPathPitch = new float[n];
        }
        for (int i = 0; i < n; i++) {
            sweepPathYaw[i] = yaws[i];
            sweepPathPitch[i] = Mth.clamp(pitches[i], clampMinPitch, clampMaxPitch);
        }
        // A path that was cleared in between is a fresh walk however the generation reads:
        // the head has been on the single-target glide and the index means nothing.
        boolean sameWalk = generation != NO_CHAIN_GEN && generation == sweepPathGen
            && sweepPathLen == n;
        sweepPathLen = n;
        sweepPathGen = generation;
        if (!sameWalk) sweepPathIndex = 0;
        // Counted on every hand-over, as it always was: `path`/`n` is the mean length of
        // the run the head was given per tick, and re-defining it to "per distinct run"
        // would move a token that has been read against measurements.
        if (cfg.diagnostics.get()) {
            diag.glidePathSum += n;
            diag.glidePathN++;
        }
    }

    public void applyFrame() {
        if (mc.player == null || !driveRotation) {
            releaseCamera();
            return;
        }

        long now = MinerClock.nowMs();
        float yaw, pitch;
        MinerState state = pace.state();

        if (state == MinerState.MINING && cfg.mineMode.get() == MineMode.Sweep) {
            float dtSec = lastSweepFrameMs == Long.MIN_VALUE ? 0f
                : Math.min(RotationSlew.MAX_FRAME_SEC,
                           Math.max(0f, (now - lastSweepFrameMs) / 1000f));
            lastSweepFrameMs = now;
            float tPitch = Mth.clamp(rotTargetPitch, clampMinPitch, clampMaxPitch);
            float paceDegPerSec = pace.sweepStepSpeed() > 0f
                ? pace.sweepStepSpeed() : cfg.sweepSpeed.get().floatValue();
            float step = retargetStep(now, dtSec, paceDegPerSec);
            // A chain that is still being WALKED drives the head; one that is walked out
            // hands back to the single-target glide, which keeps tracking the endpoint's
            // aim point as the eye moves instead of freezing the head where the last
            // waypoint used to be. The index only survives the tick boundary now (see
            // setSweepPath), so this is the state a grind reaches and rests in.
            if (sweepPathLen >= 2 && sweepPathIndex < sweepPathLen) {
                int fromIdx = sweepPathIndex;
                SweepPathGlide.Landing l = SweepPathGlide.advance(
                    serverYaw, serverPitch, sweepPathYaw, sweepPathPitch, sweepPathIndex, step);
                yaw = l.yaw();
                pitch = l.pitch();
                sweepPathIndex = l.index();
                if (cfg.diagnostics.get()) {
                    diag.glideLinks += sweepPathIndex - fromIdx;
                    if (sweepPathIndex >= sweepPathLen && step > 0f) diag.glideDry++;
                }
            } else {
                SweepAimController.Aim g =
                    SweepAimController.glide(serverYaw, serverPitch, rotTargetYaw, tPitch, step);
                yaw = g.yaw();
                pitch = g.pitch();
            }
            if (cfg.diagnostics.get()) {
                diag.glideBudgetDeg += step;
                diag.glideSpentDeg +=
                    SweepAimController.angularDistance(serverYaw, serverPitch, yaw, pitch);
            }
        } else if (state == MinerState.MINING) {
            if (miningRot != null && miningRot.active()) {
                EaseRotation.Aim a = miningRot.sample(now);
                yaw = a.yaw();
                pitch = Mth.clamp(a.pitch(), clampMinPitch, clampMaxPitch);
            } else {
                yaw = serverYaw;
                pitch = serverPitch;
            }
        } else {
            if (rot == null) {
                releaseCamera();
                return;
            }
            RotationController.Aim a = rot.sample(now, rotTargetYaw, rotTargetPitch);
            yaw = a.yaw();
            pitch = a.pitch();
        }

        float appliedYaw = yaw;
        float appliedPitch = pitch;
        boolean sweepMining = state == MinerState.MINING && cfg.mineMode.get() == MineMode.Sweep;
        boolean travelling = state == MinerState.WALKING || state == MinerState.RETURNING;
        if (sweepMining || travelling) {
            float ampScale = sweepMining ? aimTremorScale : WALK_HUMANIZE_AMP;
            float freqScale = sweepMining ? 1f : WALK_HUMANIZE_FREQ;
            if (SWEEP_WOBBLE_DEG > 0) {
                double t = now / 1000.0;
                float amp = SWEEP_WOBBLE_DEG * ampScale;
                appliedYaw += amp * (float) Math.sin(t * WOBBLE_YAW_W * freqScale);
                appliedPitch += amp * 0.5f * (float) Math.cos(t * WOBBLE_PITCH_W * freqScale);
            }
            if (SWEEP_JITTER_DEG > 0) {
                double jdt = lastJitterFrameMs == Long.MIN_VALUE ? 0.0 : (now - lastJitterFrameMs) / 1000.0;
                rotJitter.advance(jdt);
                lastJitterFrameMs = now;
                float jamp = SWEEP_JITTER_DEG * ampScale;
                appliedYaw += (float) rotJitter.yawOffset(jamp);
                appliedPitch += (float) rotJitter.pitchOffset(jamp * 0.5f);
            }
            appliedPitch = sweepMining
                ? Mth.clamp(appliedPitch, clampMinPitch, clampMaxPitch)
                : Mth.clamp(appliedPitch, -AimSafety.PITCH_LIMIT, AimSafety.PITCH_LIMIT);
        }

        // In Silent the origin must be the last PUBLISHED angle, never the player's —
        // the player never moves, so reading it would freeze the origin and the slew/GCD
        // math below would round the same delta every frame (GcdQuantizerFrozenOriginTest).
        // ServerAim.active() is true exactly when our own last publish is still the angle
        // on the wire; any release (stand-down, deactivate, mode switch) re-seeds the
        // origin from the player, which is what the server actually last saw.
        boolean silent = cfg.silent();
        boolean published = silent && ServerAim.active();
        float originYaw = published ? sentYaw : mc.player.getYRot();
        float originPitch = published ? sentPitch : mc.player.getXRot();

        float dtRot = lastRotFrameMs == Long.MIN_VALUE ? 0f
            : Math.max(0f, (now - lastRotFrameMs) / 1000f);
        lastRotFrameMs = now;
        RotationSlew.Aim out = slew.advance(originYaw, originPitch,
            appliedYaw, appliedPitch, dtRot, HEAD_SMOOTHING_MS / 1000f, headSpeedCeiling());
        appliedYaw = out.yaw();
        appliedPitch = AimSafety.sanitizePitch(out.pitch(), serverPitch);

        float gcd = mouseQuantum();
        appliedYaw = GcdQuantizer.quantise(originYaw, appliedYaw, gcd);
        appliedPitch = GcdQuantizer.quantise(originPitch, appliedPitch, gcd);

        if (!AimSafety.isWritable(appliedYaw, appliedPitch)) {
            releaseCamera();
            return;
        }

        if (silent) {
            ServerAim.publish(appliedYaw, appliedPitch);
            Rotations.serverYaw = appliedYaw;
            Rotations.serverPitch = appliedPitch;
            sentYaw = appliedYaw;
            sentPitch = appliedPitch;
        } else {
            // rotation-mode is a live setting: a Silent -> Client flip mid-run must hand
            // the outgoing rotation back rather than assume ServerAim never took it, or
            // LocalPlayerMixin keeps overriding every packet with the last published angle.
            if (ServerAim.active()) ServerAim.release();
            mc.player.setYRot(appliedYaw);
            mc.player.setXRot(appliedPitch);
            mc.player.setOldRot();
            cameraOwned = true;
        }
        serverYaw = yaw;
        serverPitch = pitch;
        lastMiningYaw = appliedYaw;
        lastMiningPitch = appliedPitch;
    }

    /**
     * Open an eased stroke for a retarget of {@code strokeDeg}, or leave the constant rate
     * alone for anything shorter.
     *
     * <p>Called from the state machine on the tick the sweep's aim CHANGES — the one place
     * that knows the stroke is a new one rather than the same one being re-handed, and the
     * place that has already measured its screen angle for the {@code max-turn-speed} cap.
     */
    public void beginRetarget(float strokeDeg, float cruiseDegPerSec) {
        if (!SweepRetargetPolicy.retargets(strokeDeg) || cruiseDegPerSec <= 0f) {
            clearRetarget();
            return;
        }
        double roll = (rotRandom.nextDouble() * 2.0 - 1.0) * SweepRetargetPolicy.VARIATION;
        long now = MinerClock.nowMs();
        float entry = SweepRetargetPolicy.carryPhase(livePhase(now));
        strokeStartMs = now;
        strokeEndMs = now
            + SweepRetargetPolicy.durationMs(strokeDeg, cruiseDegPerSec, roll, entry);
        strokeEntryPhase = entry;
        strokeCruise = cruiseDegPerSec;
        if (cfg.diagnostics.get()) {
            diag.retargets++;
            diag.retargetDeg += strokeDeg;
            diag.retargetMs += strokeEndMs - strokeStartMs;
        }
    }

    private void clearRetarget() {
        strokeStartMs = Long.MIN_VALUE;
        strokeEndMs = Long.MIN_VALUE;
        strokeCruise = 0f;
        strokeEntryPhase = 0f;
    }

    /** Where on its bell the stroke in flight has got to, or 0 when the head is at rest. */
    private float livePhase(long now) {
        if (strokeStartMs == Long.MIN_VALUE || now >= strokeEndMs) return 0f;
        float span = strokeEndMs - strokeStartMs;
        if (span <= 0f) return 0f;
        return SweepRetargetPolicy.phaseAt((now - strokeStartMs) / span, strokeEntryPhase);
    }

    /**
     * This frame's angular budget: the bell while a retarget is in flight, the flat cruise
     * once its window has closed.
     */
    private float retargetStep(long now, float dtSec, float cruiseDegPerSec) {
        if (strokeStartMs == Long.MIN_VALUE) return cruiseDegPerSec * dtSec;
        if (now >= strokeEndMs) {
            clearRetarget();
            return cruiseDegPerSec * dtSec;
        }
        if (cfg.diagnostics.get()) diag.retargetTicks++;
        return SweepRetargetPolicy.speedDegPerSec(livePhase(now), strokeCruise) * dtSec;
    }

    private void releaseCamera() {
        sweepPathLen = 0;
        sweepPathIndex = 0;
        sweepPathGen = NO_CHAIN_GEN;
        clearRetarget();
        slew.reset();
        lastRotFrameMs = Long.MIN_VALUE;
        lastSweepFrameMs = Long.MIN_VALUE;
        lastJitterFrameMs = Long.MIN_VALUE;
        cameraOwned = false;
    }

    private float headSpeedCeiling() {
        float walkCruise = RotationController.cappedCruise(
            ROTATION_SPEED_DEG * 20f * WALK_TURN_MULTIPLIER, cfg.maxTurnSpeed.get());
        float fastest = Math.max(walkCruise, cfg.sweepSpeed.get().floatValue());
        return Math.max(fastest, SLEW_MIN_CEILING) * SLEW_SPEED_HEADROOM;
    }

    public void turnTowardWalk(float desiredYaw, double targetTopY, double horizDist,
                               double distToEnd) {
        float cruise = RotationController.cappedCruise(
            ROTATION_SPEED_DEG * 20f * WALK_TURN_MULTIPLIER, cfg.maxTurnSpeed.get());

        double refEyeY = gazeHolding ? gazeEyeY : mc.player.getEyeY();
        float desiredPitch = WalkMath.computeWalkPitch(refEyeY, targetTopY, horizDist);
        if (WalkGazePolicy.shouldReAim(gazeHolding, gazeYaw, gazePitch,
                                       desiredYaw, desiredPitch, distToEnd, cfg.range.get())) {
            gazeEyeY = mc.player.getEyeY();
            gazeYaw = desiredYaw;
            gazePitch = WalkMath.computeWalkPitch(gazeEyeY, targetTopY, horizDist);
            gazeHolding = true;
        }

        rot.followFrom(cruise, mc.player.getYRot(), mc.player.getXRot());
        rotTargetYaw = gazeYaw;
        rotTargetPitch = gazePitch;
        driveRotation = true;
    }

    public void releaseGaze() {
        gazeHolding = false;
    }

    public void scheduleTransition(BlockPos pos) {
        if (mc.player == null || miningRot == null) return;
        Vec3 eyePos = mc.player.getEyePosition();

        List<Vec3> pts = scatteredAimPoints(pos, eyePos);
        Vec3 hop1;
        if (pts.isEmpty()) {
            Vec3 fallback = scanner.visibleAimPoint(pos);
            if (fallback == null) return;
            hop1 = fallback;
        } else {
            hop1 = pts.get(0);
        }

        float minP = cfg.minPitch.get().floatValue();
        float h1Yaw = yawTo(hop1, degenerateAim(pos, hop1));
        float h1Pitch = Mth.clamp(pitchTo(hop1), minP, clampMaxPitch);

        float turnDeg = AimConditioningPolicy.screenAngle(serverYaw, serverPitch, h1Yaw, h1Pitch);
        if (RotationSnapPolicy.shouldSnap(turnDeg, SMALL_TURN_SNAP_DEG)) {
            if (diag.enabled()) diag.snaps++;
            miningRot.clear();
            miningRot.queue(EaseRotation.buildSnap(h1Yaw, h1Pitch, SMALL_TURN_SNAP_MS));
            miningRot.start(serverYaw, serverPitch, MinerClock.nowMs());
            return;
        }

        long base = TRANSITION_BASE_MS + (TRANSITION_RANDOM_MS > 0
            ? rotRandom.nextInt(TRANSITION_RANDOM_MS + 1) : 0);
        double cap = cfg.maxTurnSpeed.get();
        float curve = CURVE_AMOUNT;

        miningRot.clear();
        miningRot.queue(EaseRotation.buildHop(serverYaw, serverPitch, h1Yaw, h1Pitch,
            base, cap, (rotRandom.nextBoolean() ? 1f : -1f) * curve));

        if (pts.size() >= 2 && rotRandom.nextBoolean()) {
            int half = pts.size() / 2;
            Vec3 hop2 = pts.get(half + rotRandom.nextInt(pts.size() - half));
            float h2Yaw = yawTo(hop2, degenerateAim(pos, hop2));
            float h2Pitch = Mth.clamp(pitchTo(hop2), minP, clampMaxPitch);
            float leg1 = SweepAimController.wrapDegrees(h1Yaw - serverYaw);
            float leg2 = SweepAimController.wrapDegrees(h2Yaw - h1Yaw);
            if (Math.abs(leg1 + leg2) <= SETTLE_COMPOSITE_MAX_DEG) {
                miningRot.queue(EaseRotation.buildHop(h1Yaw, h1Pitch, h2Yaw, h2Pitch,
                    base * 2L, cap, (rotRandom.nextBoolean() ? 1f : -1f) * curve));
            }
        }

        miningRot.start(serverYaw, serverPitch, MinerClock.nowMs());
    }

    private List<Vec3> scatteredAimPoints(BlockPos pos, Vec3 eyePos) {
        List<Vec3> out = new ArrayList<>();
        if (mc.level == null || mc.player == null) return out;

        VoxelShape outline = mc.level.getBlockState(pos).getShape(mc.level, pos);
        double oMinX = 0, oMinY = 0, oMinZ = 0, oSpanX = 1, oSpanY = 1, oSpanZ = 1;
        if (!outline.isEmpty()) {
            oMinX = outline.min(Direction.Axis.X);
            oMinY = outline.min(Direction.Axis.Y);
            oMinZ = outline.min(Direction.Axis.Z);
            oSpanX = Math.min(1.0, outline.max(Direction.Axis.X)) - oMinX;
            oSpanY = Math.min(1.0, outline.max(Direction.Axis.Y)) - oMinY;
            oSpanZ = Math.min(1.0, outline.max(Direction.Axis.Z)) - oMinZ;
        }

        Vec3 blockCenter = Vec3.atCenterOf(pos);
        for (Direction dir : Direction.values()) {
            Vec3 normal = new Vec3(dir.getStepX(), dir.getStepY(), dir.getStepZ());
            if (eyePos.subtract(blockCenter).dot(normal) <= 0) continue;
            if (!mc.level.getBlockState(pos.relative(dir)).isAir()) continue;
            for (double[] off : FaceScatter.pointsOnFace(
                    dir.getStepX(), dir.getStepY(), dir.getStepZ(), 20, rotRandom)) {
                Vec3 point = new Vec3(
                    pos.getX() + oMinX + off[0] * oSpanX,
                    pos.getY() + oMinY + off[1] * oSpanY,
                    pos.getZ() + oMinZ + off[2] * oSpanZ);
                if (!scanner.pitchWithinLimits(eyePos, point)) continue;
                BlockHitResult hit = mc.level.clip(new ClipContext(
                    eyePos, point,
                    ClipContext.Block.COLLIDER,
                    ClipContext.Fluid.NONE,
                    mc.player));
                if (hit == null || hit.getType() != HitResult.Type.BLOCK
                    || hit.getBlockPos().equals(pos)) {
                    out.add(point);
                }
            }
        }
        out.sort(Comparator.comparingDouble(p -> AimConditioningPolicy.screenAngle(
            serverYaw, serverPitch, yawTo(p, degenerateAim(pos, p)), pitchTo(p))));
        return out;
    }

    public float yawTo(Vec3 pos, BlockPos block) {
        return yawTo(pos, degenerateAim(block, pos));
    }

    public float yawTo(Vec3 pos, boolean degenerateBearing) {
        if (mc.player == null) return 0f;
        double diffX = pos.x - mc.player.getX();
        double diffZ = pos.z - mc.player.getZ();
        float raw = (float) Math.toDegrees(Math.atan2(diffZ, diffX)) - 90f;
        return AimConditioningPolicy.conditionYaw(serverYaw, raw, degenerateBearing);
    }

    public float pitchTo(Vec3 pos) {
        if (mc.player == null) return 0f;
        double diffX = pos.x - mc.player.getX();
        double diffY = pos.y - mc.player.getEyeY();
        double diffZ = pos.z - mc.player.getZ();
        double diffXZ = Math.sqrt(diffX * diffX + diffZ * diffZ);
        return (float) -Math.toDegrees(Math.atan2(diffY, diffXZ));
    }

    public boolean ownColumn(BlockPos pos) {
        if (mc.player == null) return false;
        BlockPos feet = mc.player.blockPosition();
        return AimConditioningPolicy.degenerate(pos.getX(), pos.getZ(), feet.getX(), feet.getZ());
    }

    private boolean degenerateAim(BlockPos block, Vec3 point) {
        if (mc.player == null) return false;
        BlockPos feet = mc.player.blockPosition();
        double dx = point.x - mc.player.getX();
        double dz = point.z - mc.player.getZ();
        return AimConditioningPolicy.degenerate(
            block.getX(), block.getZ(), feet.getX(), feet.getZ(),
            Math.hypot(dx, dz), point.y - mc.player.getEyeY());
    }
}
