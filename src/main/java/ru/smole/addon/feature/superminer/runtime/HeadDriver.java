package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import ru.smole.addon.feature.superminer.*;
import ru.smole.addon.pathfinder.WalkMath;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

/**
 * Everything that moves the head, and the single point at which an angle
 * reaches the player.
 *
 * <p>The tick decides WHERE to look and schedules the motion; {@link #applyFrame}
 * samples that motion by wall-clock time on every rendered frame, so aiming is
 * smooth at the frame rate rather than quantised to 20 Hz.
 *
 * <p><b>Three layers, in order, and the order matters.</b> A driver produces a
 * clean POSITION (a sweep glide, an eased block-to-block hop, or a bounded
 * follow turn). The humanisers add wobble and aperiodic tremor on top of the
 * applied angle only — the clean value is what feeds {@link #serverYaw} /
 * {@link #serverPitch}, so endpoint arithmetic and target selection never see
 * the noise. Finally {@link RotationSlew} TRACKS that command rather than
 * assigning it: assigning is what makes the head jerk, because a driver hand-off
 * or a tracker landing on its target moves the position by degrees in one frame,
 * and a constant-speed glide starts, stops and reverses with an instant change
 * of velocity. The slew keeps velocity continuous whatever happened upstream,
 * and because its result is built as {@code liveHead + step} the raw yaw delta on
 * the wire is bounded by the speed ceiling, and a rotation applied underneath us
 * is eased away rather than snapped back.
 */
public final class HeadDriver {

    // Rotation humanisation — the anti-cheat cosmetics.
    private static final float SWEEP_WOBBLE_DEG = 3.0f;      // slow sinusoid on the sweep glide
    private static final float SWEEP_JITTER_DEG = 0.6f;      // per-frame noise on top of it
    private static final float HEAD_SMOOTHING_MS = 40f;      // head follow time constant
    private static final float SMALL_TURN_SNAP_DEG = 30f;    // below this a turn is one snap, not an ease
    /** Public: the sweep re-aim reuses a third of it for its own short hop. */
    public static final int TRANSITION_BASE_MS = 150;        // block->block ease duration...
    private static final int TRANSITION_RANDOM_MS = 120;     // ...plus up to this much jitter
    private static final float CURVE_AMOUNT = 1.0f;          // bow in the ease path
    /** Duration (ms) of the small-turn snap-through micro-hop. Fixed and NOT
     *  floored by max-turn-speed (see EaseRotation.buildSnap), so the crosshair
     *  lands within one tick (&lt;50ms) and the break gate opens next tick. */
    private static final long SMALL_TURN_SNAP_MS = 40;
    // Sweep head "oval" humanizer: yaw and pitch oscillate at slightly different
    // (incommensurate) angular frequencies so the crosshair traces a slowly
    // precessing horizontal oval rather than a rigid ellipse or a flat line.
    private static final double WOBBLE_YAW_W = 7.4;   // rad/s (~0.85s period)
    private static final double WOBBLE_PITCH_W = 5.7; // rad/s (~1.1s period)
    /** Walking head noise, as a multiple of the mining wobble/jitter amplitude. A head
     *  that is not aiming at anything wanders further than one that is. */
    private static final float WALK_HUMANIZE_AMP = 1.8f;
    /** ...and more slowly: it is a gaze drifting, not a hand holding a crosshair steady. */
    private static final float WALK_HUMANIZE_FREQ = 0.45f;
    private static final float WALK_TURN_MULTIPLIER = 1.5f;  // face the path a bit faster than mining
    // Head-smoother speed ceiling = max(fastest driver, floor) * headroom. The
    // headroom is what lets it CATCH UP after a teleporting command without ever
    // throttling a legitimate turn; the floor covers the snap hop, which
    // deliberately ignores max-turn-speed.
    private static final float SLEW_SPEED_HEADROOM = 1.5f;
    private static final float SLEW_MIN_CEILING = 600f;      // deg/s
    /** Widest total yaw travel the two-leg block-to-block ease may compose to. Each leg
     *  is short-way on its own; only the sum can run away. A half turn is already more
     *  than any legitimate re-aim onto a single block needs. */
    private static final float SETTLE_COMPOSITE_MAX_DEG = 180f;

    /** What the mining state machine is doing, pushed rather than pulled so the
     *  dependency runs one way only. */
    public interface Pace {
        MinerState state();
        /** Sweep pace override for this pass, or 0 to use the sweep-speed setting. */
        float sweepStepSpeed();
    }

    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final MinerSettings cfg;
    private final BlockScanner scanner;
    private final MinerDiagnostics diag;
    private Pace pace;

    /** The applied rotation, kept CLEAN of wobble, jitter and slew lag: the
     *  endpoint/reached arithmetic and target selection read these. */
    public float serverYaw, serverPitch;
    private float lastMiningYaw, lastMiningPitch;

    public long lastSweepFrameMs = Long.MIN_VALUE; // per-frame dt for the Sweep constant-velocity drive
    private final RotationJitter rotJitter = new RotationJitter(new Random());
    private long lastJitterFrameMs = Long.MIN_VALUE;
    private long lastRotFrameMs = Long.MIN_VALUE;

    public RotationController rot;   // walking/returning FOLLOW turn
    public EaseRotation miningRot;   // mining eased block-to-block transition
    private final RotationSlew slew = new RotationSlew();

    private boolean cameraOwned = false;  // did the last frame actually apply our rotation?
    private final Random rotRandom = new Random();

    /** May the frame handler move the head at all this tick? */
    public boolean driveRotation = false;
    public float rotTargetYaw, rotTargetPitch;
    /** Per-target endpoint pitch clamp (dig-down exempt). */
    public float clampMaxPitch = 90f;

    // The walking gaze HOLD. A real player turns toward where they are going, aims once,
    // runs, and only aims again when they can actually do something about it — so the
    // walk head is not a servo on a live target. gazeEyeY is the eye height the held
    // pitch was computed from, latched deliberately: recomputing it from the LIVE eye
    // made a jump pitch the head down ~17 degrees on the way up and back on the way
    // down, an exact counter-rotation pinning the crosshair through the whole arc, which
    // no hand on a mouse can do. See WalkGazePolicy.
    private boolean gazeHolding = false;
    private float gazeYaw, gazePitch;
    private double gazeEyeY;

    // Committed mining heading: the reference the sweep SELECTS against, frozen
    // across brief WALKING excursions so a reposition turn does not yank the aim
    // to a block behind the player (the "digs a block behind, then turns back"
    // oscillation). Re-synced to the live head once the player has genuinely
    // repositioned. See AimReferencePolicy.
    public float aimRefYaw, aimRefPitch;
    public boolean aimRefValid = false;
    public double aimRefX, aimRefZ;

    public HeadDriver(MinerSettings cfg, BlockScanner scanner, MinerDiagnostics diag) {
        this.cfg = cfg;
        this.scanner = scanner;
        this.diag = diag;
    }

    /** Wiring, done once the state machine exists. */
    public void setPace(Pace pace) {
        this.pace = pace;
    }

    // ------------------------------------------------------------- lifecycle

    public void reset() {
        rot = new RotationController();
        miningRot = new EaseRotation();
        driveRotation = false;
        cameraOwned = false;
        aimRefValid = false;
        gazeHolding = false;
        rotJitter.reset();
        lastJitterFrameMs = Long.MIN_VALUE;
        if (mc.player != null) {
            serverYaw = mc.player.getYaw();
            serverPitch = mc.player.getPitch();
            lastMiningYaw = serverYaw;
            lastMiningPitch = serverPitch;
            rot.sync(serverYaw, serverPitch);
            slew.reset();
            lastRotFrameMs = Long.MIN_VALUE;
        }
    }

    /**
     * Put the head back where we last had it, on deactivate.
     *
     * <p>Only while the head is still where WE last put it. Once it is not — we
     * stopped driving (idle, rotate off, a screen opened) and the player took the
     * mouse back — assigning the saved angle would emit the whole difference in a
     * single packet, outside the slew and outside every bound it enforces. The
     * permitted case is by construction a sub-RESTORE_MAX_DEG write, and the yaw
     * goes on as a wrapped DELTA so even that cannot cross the seam.
     */
    public void restoreOnDeactivate() {
        if (cfg.rotate.get() && mc.player != null && cameraOwned
                && AimSafety.restorable(mc.player.getYaw(), mc.player.getPitch(),
                                        lastMiningYaw, lastMiningPitch, AimSafety.RESTORE_MAX_DEG)) {
            mc.player.setYaw(SweepAimController.continuousYaw(mc.player.getYaw(), lastMiningYaw));
            mc.player.setPitch(AimSafety.sanitizePitch(lastMiningPitch, mc.player.getPitch()));
            // Same reason as the frame writer: leaving lastYaw on the pre-restore angle
            // would make the camera lerp the restore across the rest of the tick.
            mc.player.updateLastAngles();
        }
        cameraOwned = false;
    }

    // ------------------------------------------------------------ frame drive

    /** Sample the rotation driver by wall-clock time and apply it to the player. */
    public void applyFrame() {
        if (mc.player == null || !driveRotation) {
            releaseCamera();
            return;
        }

        long now = MinerClock.nowMs();
        float yaw, pitch;
        MinerState state = pace.state();

        if (state == MinerState.MINING && cfg.mineMode.get() == MineMode.Sweep) {
            // Sweep: glide toward the target at a constant sweep-speed with NO
            // ease-out braking, so the head never decelerates to a stop on a
            // block — it crosses the mass continuously. Not floored/capped by
            // max-turn-speed (that is the whole point of the mode).
            // Clamped to the same ceiling the head is allowed to integrate in one step.
            // Unclamped, the first frame after any pause (a screen, a failsafe hold, a
            // chunk hitch) gets the whole wall-clock gap, `paceDegPerSec * dtSec` is
            // enormous, and glide() lands the command exactly on the target in that one
            // frame — a command teleport the slew then has to absorb, which is precisely
            // the transient it exists to avoid.
            float dtSec = lastSweepFrameMs == Long.MIN_VALUE ? 0f
                : Math.min(RotationSlew.MAX_FRAME_SEC,
                           Math.max(0f, (now - lastSweepFrameMs) / 1000f));
            lastSweepFrameMs = now;
            float tPitch = MathHelper.clamp(rotTargetPitch, cfg.minPitch.get().floatValue(), clampMaxPitch);
            // Pace chosen with the endpoint: sweep-speed for a normal pass,
            // max-turn-speed for a forced re-aim wider than one pass.
            float paceDegPerSec = pace.sweepStepSpeed() > 0f
                ? pace.sweepStepSpeed() : cfg.sweepSpeed.get().floatValue();
            float step = paceDegPerSec * dtSec;
            SweepAimController.Aim g =
                SweepAimController.glide(serverYaw, serverPitch, rotTargetYaw, tPitch, step);
            yaw = g.yaw();
            pitch = g.pitch();
        } else if (state == MinerState.MINING) {
            // Mining uses the eased block-to-block transition. While a transition
            // is in flight, sample it; once it arrives (or before the first one
            // is scheduled) hold the last applied look so the head never snaps.
            if (miningRot != null && miningRot.active()) {
                EaseRotation.Aim a = miningRot.sample(now);
                yaw = a.yaw();
                pitch = MathHelper.clamp(a.pitch(), cfg.minPitch.get().floatValue(), clampMaxPitch);
            } else {
                yaw = serverYaw;
                pitch = serverPitch;
            }
        } else {
            // Walking/returning: the bounded-rate FOLLOW turn toward the path.
            if (rot == null) {
                releaseCamera();
                return;
            }
            RotationController.Aim a = rot.sample(now, rotTargetYaw, rotTargetPitch);
            yaw = a.yaw();
            pitch = a.pitch();
        }

        // Organic "oval" humanizer: overlay a small yaw+pitch oscillation on the ACTUAL
        // head so the crosshair traces a slowly drifting horizontal oval, not a rigid
        // line — the clean driver value (yaw/pitch) is still what feeds
        // serverYaw/serverPitch, so the endpoint/reached math and targeting are
        // untouched; only the rendered/broken crosshair wobbles.
        //
        // This used to run for Sweep MINING only, which left the head perfectly
        // noise-free in exactly the state where other players actually watch it: running
        // across open ground, where the walk FOLLOW brakes to a dead stop on its target
        // and then tracks it with zero error. A held gaze that never trembles is a
        // stiller head than a hand can hold. So WALKING/RETURNING gets the same
        // treatment, wider and slower, because a head that is not aiming at anything
        // drifts more than one that is.
        float appliedYaw = yaw;
        float appliedPitch = pitch;
        boolean sweepMining = state == MinerState.MINING && cfg.mineMode.get() == MineMode.Sweep;
        boolean travelling = state == MinerState.WALKING || state == MinerState.RETURNING;
        if (sweepMining || travelling) {
            float ampScale = sweepMining ? 1f : WALK_HUMANIZE_AMP;
            float freqScale = sweepMining ? 1f : WALK_HUMANIZE_FREQ;
            if (SWEEP_WOBBLE_DEG > 0) {
                double t = now / 1000.0;
                float amp = SWEEP_WOBBLE_DEG * ampScale;
                appliedYaw += amp * (float) Math.sin(t * WOBBLE_YAW_W * freqScale);
                appliedPitch += amp * 0.5f * (float) Math.cos(t * WOBBLE_PITCH_W * freqScale);
            }
            // Aperiodic tremor on top of the (regular) wobble/glide so the head
            // path never repeats — the smooth curve is the bot tell.
            if (SWEEP_JITTER_DEG > 0) {
                double jdt = lastJitterFrameMs == Long.MIN_VALUE ? 0.0 : (now - lastJitterFrameMs) / 1000.0;
                rotJitter.advance(jdt);
                lastJitterFrameMs = now;
                float jamp = SWEEP_JITTER_DEG * ampScale;
                appliedYaw += (float) rotJitter.yawOffset(jamp);
                appliedPitch += (float) rotJitter.pitchOffset(jamp * 0.5f);
            }
            // The mining pitch clamp is a per-target endpoint bound and means nothing
            // while walking; there the vanilla limit is the only one that applies.
            appliedPitch = sweepMining
                ? MathHelper.clamp(appliedPitch, cfg.minPitch.get().floatValue(), clampMaxPitch)
                : MathHelper.clamp(appliedPitch, -AimSafety.PITCH_LIMIT, AimSafety.PITCH_LIMIT);
        }

        // Single choke point — see the class comment for why this TRACKS rather
        // than assigns.
        float dtRot = lastRotFrameMs == Long.MIN_VALUE ? 0f
            : Math.max(0f, (now - lastRotFrameMs) / 1000f);
        lastRotFrameMs = now;
        RotationSlew.Aim out = slew.advance(mc.player.getYaw(), mc.player.getPitch(),
            appliedYaw, appliedPitch, dtRot, HEAD_SMOOTHING_MS / 1000f, headSpeedCeiling());
        appliedYaw = out.yaw();
        appliedPitch = AimSafety.sanitizePitch(out.pitch(), serverPitch);

        // The last guard before the wire. A non-finite angle survives a clamp —
        // MathHelper.clamp is min(max(v,lo),hi) and both propagate NaN — and would go
        // straight out in the movement packet, where Grim's BadPacketsD is waiting;
        // that check is live by default and its source comment reads "// Ban.".
        // Dropping one frame of aim costs a frame; emitting the packet costs the
        // account. Re-prime so the next frame anchors on the live head.
        if (!AimSafety.isWritable(appliedYaw, appliedPitch)) {
            releaseCamera();
            return;
        }

        mc.player.setYaw(appliedYaw);
        mc.player.setPitch(appliedPitch);
        // ...and carry lastYaw/lastPitch with it. The camera does not render `yaw`; it
        // renders MathHelper.lerpAngleDegrees(tickProgress, lastYaw, yaw) — Camera.update
        // goes through Entity#getLerpedYaw — and lastYaw is only re-snapshotted ONCE PER
        // TICK, in baseTick. Writing yaw per FRAME and leaving lastYaw behind therefore
        // renders the head against a stale tick-boundary anchor: inside every tick the
        // drawn angular velocity ramps from zero to twice the true rate and resets at the
        // boundary, a 20 Hz ripple of v/80 degrees — 6.25 at sweep-speed 500. Dense
        // sampling hides it at 60 fps; at a low frame rate the sampling phase inside each
        // tick aliases and consecutive frames draw wildly unequal, sometimes reversed,
        // steps. That is the "camera shakes strangely at low fps" report. Vanilla's own
        // per-frame look path avoids exactly this: Entity#changeLookDirection advances
        // lastYaw by the SAME delta it adds to yaw, which is why mouse look is never
        // lerped. updateLastAngles() is the public one-liner that does it for us.
        mc.player.updateLastAngles();
        cameraOwned = true;
        serverYaw = yaw;
        serverPitch = pitch;
        // Record the applied mining look so the deactivate restore snaps back to
        // where the crosshair actually ended.
        lastMiningYaw = appliedYaw;
        lastMiningPitch = appliedPitch;
    }

    /**
     * Stop driving the head this frame and forget every per-frame clock.
     *
     * <p>Drop the carried velocity and the command history so resuming eases from a
     * standstill instead of flinging the head with a stale frame gap, and give up
     * ownership of the camera — anything that happens to it from here is the player's,
     * and the deactivate restore must not claim it back.
     *
     * <p>All THREE clocks are forgotten, not just the slew's. They were not, and the two
     * that were missed are the ones that survive a pause: the sweep glide clock was
     * re-armed only on entering MINING and the jitter clock only on activation, so the
     * first frame after a screen, a failsafe hold or a chunk hitch handed each of them
     * the entire wall-clock gap — an enormous glide step and a full-amplitude tremor
     * kick, both of which then had to be absorbed as transients.
     */
    private void releaseCamera() {
        slew.reset();
        lastRotFrameMs = Long.MIN_VALUE;
        lastSweepFrameMs = Long.MIN_VALUE;
        lastJitterFrameMs = Long.MIN_VALUE;
        cameraOwned = false;
    }

    /** Angular speed ceiling for the head smoother: the fastest any driver is
     *  ever MEANT to turn, plus headroom so correcting a lag never throttles a
     *  legitimate turn. This is also the speed a teleporting command is served
     *  at, so the head never moves faster than the module's own fastest sweep. */
    private float headSpeedCeiling() {
        float walkCruise = RotationController.cappedCruise(
            cfg.rotationSpeed.get().floatValue() * 20f * WALK_TURN_MULTIPLIER, cfg.maxTurnSpeed.get());
        float fastest = Math.max(walkCruise, cfg.sweepSpeed.get().floatValue());
        // Floor covers the drivers that deliberately ignore max-turn-speed (the
        // small-turn snap hop), so smoothing never stretches one of those out.
        return Math.max(fastest, SLEW_MIN_CEILING) * SLEW_SPEED_HEADROOM;
    }

    // ---------------------------------------------------------- walking gaze

    /**
     * Bounded-speed body turn used while WALKING/RETURNING (independent of the
     * {@code rotate} setting): the tick sets the follow target + rate, the frame
     * handler applies it smoothly.
     *
     * <p>The target is a HELD gaze, not the live bearing. Recomputing it every tick and
     * re-applying it every frame — which is what this used to do — gives a head that
     * tracks the destination with literally zero error for the whole approach, through
     * jumps and step-ups, while the humanisers that exist for mining are switched off.
     * A player instead turns toward the target, aims once, runs, and aims again when the
     * block is close enough to mine. {@link WalkGazePolicy} is that rule; the pitch is
     * computed from the eye height latched at aim time so body bob moves the view rather
     * than being cancelled out of it.
     *
     * @param desiredYaw  live bearing to walk along (path look-ahead, or the target)
     * @param targetTopY  world Y of the surface being walked to, for the pitch
     * @param horizDist   horizontal blocks to it — the pitch geometry
     * @param distToEnd   horizontal blocks to the END of the trip. Distinct from
     *                    {@code horizDist} on the pathfinder walker, where the "target" is
     *                    the next A* waypoint about a block away: feeding THAT to the gaze
     *                    makes it read "arrived, inside mining range" on every tick of the
     *                    walk, and the hold never engages at all.
     */
    public void turnTowardWalk(float desiredYaw, double targetTopY, double horizDist,
                               double distToEnd) {
        // Cap the cruise at max-turn-speed, the same ceiling the mining turn
        // respects. Without it the walk FOLLOW whips at rotationSpeed*20*1.5
        // (750 deg/s by default) — ~3x the softened mining speed — so leaving a
        // block to face another target snapped where the mining sweeps were
        // gentle. 0 = no cap (old fast turn).
        float cruise = RotationController.cappedCruise(
            cfg.rotationSpeed.get().floatValue() * 20f * WALK_TURN_MULTIPLIER, cfg.maxTurnSpeed.get());

        // Measure the drift against the LATCHED eye height, so what re-aims the head is
        // the approach actually closing, never the body bobbing.
        double refEyeY = gazeHolding ? gazeEyeY : mc.player.getEyeY();
        float desiredPitch = WalkMath.computeWalkPitch(refEyeY, targetTopY, horizDist);
        if (WalkGazePolicy.shouldReAim(gazeHolding, gazeYaw, gazePitch,
                                       desiredYaw, desiredPitch, distToEnd, cfg.range.get())) {
            gazeEyeY = mc.player.getEyeY();
            gazeYaw = desiredYaw;
            gazePitch = WalkMath.computeWalkPitch(gazeEyeY, targetTopY, horizDist);
            gazeHolding = true;
        }

        // Anchor a fresh walk turn to the LIVE look. rot's follow anchor only
        // advances while walking (applyFrame samples it); across a MINING stretch
        // it freezes at the mining-entry heading while the sweep drives the real
        // head far away. Starting follow from that stale anchor snapped the view
        // to a random side for one frame before easing to the path — the "flick to
        // the side on a new path". followFrom re-anchors on REST->FOLLOW only, so
        // an in-progress walk turn keeps easing uninterrupted.
        rot.followFrom(cruise, mc.player.getYaw(), mc.player.getPitch());
        rotTargetYaw = gazeYaw;
        rotTargetPitch = gazePitch;
        driveRotation = true;
    }

    /** Drop the held walk gaze so the next approach aims fresh. */
    public void releaseGaze() {
        gazeHolding = false;
    }

    // ------------------------------------------------------ mining transition

    /**
     * Schedule an eased head-turn to {@code pos}: aim at a scattered point on
     * its visible face (nearest by angle), over a randomized, distance-scaled
     * duration with a random easing curve and Bezier bow; ~50% of the time add a
     * second "settle" hop to a farther point at double the duration. Faithful
     * port of MightyMiner's BreakingState.initializeRotation.
     */
    public void scheduleTransition(BlockPos pos) {
        if (mc.player == null || miningRot == null) return;
        Vec3d eyePos = mc.player.getEyePos();

        List<Vec3d> pts = scatteredAimPoints(pos, eyePos);
        Vec3d hop1;
        if (pts.isEmpty()) {
            Vec3d fallback = scanner.visibleAimPoint(pos);
            if (fallback == null) return;         // unreachable: leave the head put
            hop1 = fallback;
        } else {
            hop1 = pts.get(0);
        }

        float minP = cfg.minPitch.get().floatValue();
        float h1Yaw = yawTo(hop1, degenerateAim(pos, hop1));
        float h1Pitch = MathHelper.clamp(pitchTo(hop1), minP, clampMaxPitch);

        // Small-turn snap-through: an adjacent-block or straight-down continuation
        // barely moves the crosshair, so the full humanized ease (below) would only
        // hold the break gate shut — getCrosshairBlock() must report the new block
        // before a swing lands — for ~2-3 ticks/block with no anti-cheat benefit.
        // In-game this stall was ~14 of 20 mining ticks (flat ~6 BPS vs a
        // straight-down bore's ~20). Land the tiny turn in a single ~1-tick
        // micro-hop (no scatter second hop, no bow) so mining resumes at break
        // speed; the full ease is kept for large repositioning turns.
        // Screen-weighted: the whole point of the gate is "does the crosshair barely
        // move", and for a straight-down continuation the raw yaw term is meaningless
        // noise that can read as a 170 degree turn and refuse the snap — which is
        // exactly how a dig-down ended up commanding a slow full-speed spin.
        float turnDeg = AimConditioningPolicy.screenAngle(serverYaw, serverPitch, h1Yaw, h1Pitch);
        if (RotationSnapPolicy.shouldSnap(turnDeg, SMALL_TURN_SNAP_DEG)) {
            if (diag.enabled()) diag.snaps++;
            miningRot.clear();
            // Fixed-duration micro-hop, NOT floored by max-turn-speed — the small
            // flick to a neighbour must land in ~1 tick so the break gate opens.
            miningRot.queue(EaseRotation.buildSnap(h1Yaw, h1Pitch, SMALL_TURN_SNAP_MS));
            miningRot.start(serverYaw, serverPitch, MinerClock.nowMs());
            return;
        }

        long base = TRANSITION_BASE_MS + (TRANSITION_RANDOM_MS > 0
            ? rotRandom.nextInt(TRANSITION_RANDOM_MS + 1) : 0);
        double cap = cfg.maxTurnSpeed.get();
        float curve = CURVE_AMOUNT;

        // Every hop starts from rest (EASE_IN_OUT_SINE) so the head ramps up
        // instead of lurching at peak speed on frame one — see buildHop. The
        // randomized duration and signed Bezier bow keep the motion human, not
        // uniform.
        miningRot.clear();
        miningRot.queue(EaseRotation.buildHop(serverYaw, serverPitch, h1Yaw, h1Pitch,
            base, cap, (rotRandom.nextBoolean() ? 1f : -1f) * curve));

        // Settle hop: a second drift to a farther point on the same block.
        if (pts.size() >= 2 && rotRandom.nextBoolean()) {
            int half = pts.size() / 2;                                          // >= 1
            Vec3d hop2 = pts.get(half + rotRandom.nextInt(pts.size() - half));  // farther half
            float h2Yaw = yawTo(hop2, degenerateAim(pos, hop2));
            float h2Pitch = MathHelper.clamp(pitchTo(hop2), minP, clampMaxPitch);
            // Each leg takes the short way round on its own, but nothing measured the
            // SUM: two legs that happen to travel the same way compose into a turn no
            // single leg could ever command, and on a block whose scatter points ring
            // the player (the exposed face of an underfoot block) that reached most of a
            // full circle. Bound the composite; the first hop alone is a complete,
            // correct aim, so dropping the drift costs only some humanising.
            float leg1 = SweepAimController.wrapDegrees(h1Yaw - serverYaw);
            float leg2 = SweepAimController.wrapDegrees(h2Yaw - h1Yaw);
            if (Math.abs(leg1 + leg2) <= SETTLE_COMPOSITE_MAX_DEG) {
                miningRot.queue(EaseRotation.buildHop(h1Yaw, h1Pitch, h2Yaw, h2Pitch,
                    base * 2L, cap, (rotRandom.nextBoolean() ? 1f : -1f) * curve));
            }
        }

        miningRot.start(serverYaw, serverPitch, MinerClock.nowMs());
    }

    /**
     * Scattered, eye-visible aim points on {@code pos}'s exposed faces, sorted
     * nearest-angle first from the current look. Reuses the same face-selection
     * and COLLIDER-raycast visibility test as the scanner's aim-point search.
     */
    private List<Vec3d> scatteredAimPoints(BlockPos pos, Vec3d eyePos) {
        List<Vec3d> out = new ArrayList<>();
        if (mc.world == null || mc.player == null) return out;

        Vec3d blockCenter = Vec3d.ofCenter(pos);
        for (Direction dir : Direction.values()) {
            Vec3d normal = new Vec3d(dir.getOffsetX(), dir.getOffsetY(), dir.getOffsetZ());
            if (eyePos.subtract(blockCenter).dotProduct(normal) <= 0) continue; // face away
            if (!mc.world.getBlockState(pos.offset(dir)).isAir()) continue;      // occluded
            for (double[] off : FaceScatter.pointsOnFace(
                    dir.getOffsetX(), dir.getOffsetY(), dir.getOffsetZ(), 20, rotRandom)) {
                Vec3d point = new Vec3d(pos.getX() + off[0], pos.getY() + off[1], pos.getZ() + off[2]);
                if (!scanner.pitchWithinLimits(eyePos, point)) continue;
                BlockHitResult hit = mc.world.raycast(new RaycastContext(
                    eyePos, point,
                    RaycastContext.ShapeType.COLLIDER,
                    RaycastContext.FluidHandling.NONE,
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

    // --------------------------------------------------------------- aim math

    /**
     * The yaw that faces the aim point {@code pos} on block {@code block} —
     * <em>conditioned</em>, because for a target in the player's own column the raw
     * bearing is meaningless.
     *
     * <p>The bearing is {@code atan2} over the HORIZONTAL offset. For a block underfoot
     * that offset is a fraction of a block, so the result is numerical noise: standing at
     * (100.62, 200.44) over block (100, 63, 200) the aim point (100.5, 63.95, 200.5)
     * bears +63.4 degrees; creeping a quarter block to (100.38, 200.56) flips it to
     * -116.6. Commanding that is a 180 degree head swing at pitch 85, where the crosshair
     * does not visibly move at all — the reported "turns the wrong way, looks suspicious".
     * Those targets are not rare: the aim-point search produces them deliberately for
     * dig-down and layer mining, and the pitch limits exempt them on purpose.
     *
     * <p>The question is decided by which COLUMN the block is in, never by how close the
     * aim point happens to be — see {@link AimConditioningPolicy#degenerate}, which
     * records what the distance threshold this replaced did to the head. A block's own
     * column is exactly the set of targets whose bearing can invert under the player.
     */
    public float yawTo(Vec3d pos, BlockPos block) {
        return yawTo(pos, degenerateAim(block, pos));
    }

    /**
     * As {@link #yawTo(Vec3d, BlockPos)}, for callers that have already resolved the
     * column test (a per-block answer being reused across many scatter points on that
     * block's faces).
     */
    public float yawTo(Vec3d pos, boolean degenerateBearing) {
        if (mc.player == null) return 0f;
        double diffX = pos.x - mc.player.getX();
        double diffZ = pos.z - mc.player.getZ();
        float raw = (float) Math.toDegrees(Math.atan2(diffZ, diffX)) - 90f;
        return AimConditioningPolicy.conditionYaw(serverYaw, raw, degenerateBearing);
    }

    public float pitchTo(Vec3d pos) {
        if (mc.player == null) return 0f;
        double diffX = pos.x - mc.player.getX();
        double diffY = pos.y - mc.player.getEyeY();
        double diffZ = pos.z - mc.player.getZ();
        double diffXZ = Math.sqrt(diffX * diffX + diffZ * diffZ);
        return (float) -Math.toDegrees(Math.atan2(diffY, diffXZ));
    }

    /** Whether {@code pos} sits in the player's own block column — half the question a
     *  bearing has to pass; see {@link #degenerateAim} for the other half. */
    public boolean ownColumn(BlockPos pos) {
        if (mc.player == null) return false;
        BlockPos feet = mc.player.getBlockPos();
        return AimConditioningPolicy.degenerate(pos.getX(), pos.getZ(), feet.getX(), feet.getZ());
    }

    /**
     * Whether the bearing to {@code point} on {@code block} may be thrown away.
     *
     * <p>Asked per AIM POINT, not per block, and that is the fix of 2026-08-04: the
     * points {@code findVisibleAimPoint} offers for one block range from its top face
     * to its side faces, and they are not all the same look. A block two levels up in
     * the player's own column is aimed at through its BOTTOM FACE — a ~55 degree
     * look, whose bearing is the only thing that puts the crosshair on it — while the
     * block underfoot is aimed at nearly straight down, where the bearing is noise.
     * One answer per block cannot be right for both, and the one it gave parked the
     * head. See {@link AimConditioningPolicy#degenerate(int, int, int, int, double,
     * double)}.
     */
    private boolean degenerateAim(BlockPos block, Vec3d point) {
        if (mc.player == null) return false;
        BlockPos feet = mc.player.getBlockPos();
        double dx = point.x - mc.player.getX();
        double dz = point.z - mc.player.getZ();
        return AimConditioningPolicy.degenerate(
            block.getX(), block.getZ(), feet.getX(), feet.getZ(),
            Math.hypot(dx, dz), point.y - mc.player.getEyeY());
    }
}
