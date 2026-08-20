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
    /** Total one-sided yaw excursion the two humanisers can reach together, in degrees.
     *  Published because it is only meaningful next to the ANGULAR SIZE OF THE TARGET:
     *  a quarter of a block at reach, which is nothing against a full cube and the whole
     *  block against a skull. See {@link SubCubeAimPolicy}. */
    public static final float SWEEP_EXCURSION_DEG = SWEEP_WOBBLE_DEG + SWEEP_JITTER_DEG;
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

    private final Minecraft mc = Minecraft.getInstance();
    private final MinerSettings cfg;
    private final BlockScanner scanner;
    private final MinerDiagnostics diag;
    private Pace pace;

    /** The applied rotation, kept CLEAN of wobble, jitter and slew lag: the
     *  endpoint/reached arithmetic and target selection read these. */
    public float serverYaw, serverPitch;

    /** Humaniser amplitude for the CURRENT target, as a fraction of the full excursion.
     *  1 for every full cube — the tremor is a quarter of a block wide and cannot walk
     *  the crosshair off one. Shrunk by the state machine when the target is smaller
     *  than the tremor is wide, which is the only case where the cosmetics were costing
     *  the crosshair the block. See {@link SubCubeAimPolicy#tremorScale}. */
    public float aimTremorScale = 1f;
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

    /**
     * The chain of aim points the current sweep pass is walking, in glide order, already
     * pitch-clamped — or length 0 for the single-target glide every other branch uses.
     *
     * <p>This is the whole of the duty-cycle fix. The single-target glide lands on its
     * target and then returns that identical point for every remaining frame of the tick,
     * because the target is rewritten once per TICK and the glide runs once per FRAME.
     * Measured: 245 deg/s of head against a 500 deg/s setting, i.e. the command is parked
     * for half of every tick. Handing it the chain — which the state machine already builds,
     * already in glide order — lets it keep moving instead. See SweepPathGlide.
     */
    private float[] sweepPathYaw, sweepPathPitch;
    private int sweepPathLen = 0;
    /** The waypoint the head is travelling toward; walked forward across the tick's frames
     *  and reset whenever a new path is handed over. */
    private int sweepPathIndex = 0;
    /** Per-target endpoint pitch clamp (dig-down exempt). */
    public float clampMaxPitch = 90f;
    /** Per-target endpoint pitch clamp upward — the mirror of {@link #clampMaxPitch},
     *  relaxed past min-pitch for a ceiling target the same way that one is relaxed past
     *  max-pitch for the dig underfoot. See {@code CeilingReachPolicy}. Both are set per
     *  target on every mining tick, and neither applies while walking (the travel gaze
     *  runs on {@code AimSafety.PITCH_LIMIT}), so a relaxed value cannot go stale. */
    public float clampMinPitch = -90f;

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
            serverYaw = mc.player.getYRot();
            serverPitch = mc.player.getXRot();
            lastMiningYaw = serverYaw;
            lastMiningPitch = serverPitch;
            rot.sync(serverYaw, serverPitch);
            slew.reset();
            lastRotFrameMs = Long.MIN_VALUE;
        }
    }

    /**
     * The rotation lattice for the current sensitivity, or 0 — which
     * {@link GcdQuantizer#quantise} reads as "leave it alone" — when vanilla's own stream
     * is not on that lattice either. Smooth camera is the case: it runs the mouse deltas
     * through {@code SmoothDouble}, so the integer-count argument does not hold and
     * quantising would move the head away from what vanilla would have produced.
     */
    private float mouseQuantum() {
        return mc.options == null || mc.options.smoothCamera ? 0f
            : GcdQuantizer.quantum(mc.options.sensitivity().get());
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
                && AimSafety.restorable(mc.player.getYRot(), mc.player.getXRot(),
                                        lastMiningYaw, lastMiningPitch, AimSafety.RESTORE_MAX_DEG)) {
            float gcd = mouseQuantum();
            mc.player.setYRot(GcdQuantizer.quantise(mc.player.getYRot(),
                SweepAimController.continuousYaw(mc.player.getYRot(), lastMiningYaw), gcd));
            mc.player.setXRot(GcdQuantizer.quantise(mc.player.getXRot(),
                AimSafety.sanitizePitch(lastMiningPitch, mc.player.getXRot()), gcd));
            // Same reason as the frame writer: leaving lastYaw on the pre-restore angle
            // would make the camera lerp the restore across the rest of the tick.
            mc.player.setOldRot();
        }
        cameraOwned = false;
    }

    // ------------------------------------------------------------ frame drive

    /** Sample the rotation driver by wall-clock time and apply it to the player. */
    /**
     * Hand the sweep the chain to walk this tick, or clear it.
     *
     * <p>Called once a tick and ONLY when the aim actually came from the chain: every other
     * aim source (the metric pass pick, a forced re-aim, the body pin, the front drill, a
     * held commit) is a single deliberate target and keeps the single-target glide it has
     * always had. Passing fewer than two points clears the path for the same reason.
     *
     * <p>Pitches are clamped here rather than at the call site because the clamp band is
     * this class's own state and moves with the dig-down exemption.
     */
    public void setSweepPath(float[] yaws, float[] pitches) {
        int n = (yaws == null || pitches == null) ? 0 : Math.min(yaws.length, pitches.length);
        if (n < 2) {
            sweepPathLen = 0;
            sweepPathIndex = 0;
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
        sweepPathLen = n;
        sweepPathIndex = 0;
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
            float tPitch = Mth.clamp(rotTargetPitch, clampMinPitch, clampMaxPitch);
            // Pace chosen with the endpoint: sweep-speed for a normal pass,
            // max-turn-speed for a forced re-aim wider than one pass.
            float paceDegPerSec = pace.sweepStepSpeed() > 0f
                ? pace.sweepStepSpeed() : cfg.sweepSpeed.get().floatValue();
            float step = paceDegPerSec * dtSec;
            if (sweepPathLen >= 2) {
                int fromIdx = sweepPathIndex;
                SweepPathGlide.Landing l = SweepPathGlide.advance(
                    serverYaw, serverPitch, sweepPathYaw, sweepPathPitch, sweepPathIndex, step);
                yaw = l.yaw();
                pitch = l.pitch();
                sweepPathIndex = l.index();
                if (cfg.diagnostics.get()) {
                    diag.glideLinks += sweepPathIndex - fromIdx;
                    // Budget left on the table because the chain ran out, not because the
                    // head arrived. This is the term the chain walk CANNOT fix — it says the
                    // pass is too short, which is a question for the picker. See
                    // SweepPassPolicy.
                    if (sweepPathIndex >= sweepPathLen && step > 0f) diag.glideDry++;
                }
            } else {
                SweepAimController.Aim g =
                    SweepAimController.glide(serverYaw, serverPitch, rotTargetYaw, tPitch, step);
                yaw = g.yaw();
                pitch = g.pitch();
            }
            if (cfg.diagnostics.get()) {
                // The duty cycle itself, measured where it happens: what the frame was
                // allowed to spend against what it actually spent. 49% is the number this
                // whole change exists to move.
                diag.glideBudgetDeg += step;
                diag.glideSpentDeg +=
                    SweepAimController.angularDistance(serverYaw, serverPitch, yaw, pitch);
            }
        } else if (state == MinerState.MINING) {
            // Mining uses the eased block-to-block transition. While a transition
            // is in flight, sample it; once it arrives (or before the first one
            // is scheduled) hold the last applied look so the head never snaps.
            if (miningRot != null && miningRot.active()) {
                EaseRotation.Aim a = miningRot.sample(now);
                yaw = a.yaw();
                pitch = Mth.clamp(a.pitch(), clampMinPitch, clampMaxPitch);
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
            // Mining amplitude is per-TARGET, not a constant: the tremor is written in
            // degrees and a degree is worth more screen distance than a small block is
            // wide. Walking keeps the flat multiplier — there is no target to walk the
            // crosshair off, which is exactly why that head is allowed to wander further.
            float ampScale = sweepMining ? aimTremorScale : WALK_HUMANIZE_AMP;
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
                ? Mth.clamp(appliedPitch, clampMinPitch, clampMaxPitch)
                : Mth.clamp(appliedPitch, -AimSafety.PITCH_LIMIT, AimSafety.PITCH_LIMIT);
        }

        // Single choke point — see the class comment for why this TRACKS rather
        // than assigns.
        float dtRot = lastRotFrameMs == Long.MIN_VALUE ? 0f
            : Math.max(0f, (now - lastRotFrameMs) / 1000f);
        lastRotFrameMs = now;
        RotationSlew.Aim out = slew.advance(mc.player.getYRot(), mc.player.getXRot(),
            appliedYaw, appliedPitch, dtRot, HEAD_SMOOTHING_MS / 1000f, headSpeedCeiling());
        appliedYaw = out.yaw();
        appliedPitch = AimSafety.sanitizePitch(out.pitch(), serverPitch);

        // ...and onto the lattice a mouse can reach. Vanilla derives every rotation delta
        // from an integer count of mouse counts, so the spacing between the angles a
        // player can emit is fixed by the sensitivity; a float degree assigned here lands
        // between the rungs, and that spacing is exactly what an anticheat's aim processor
        // measures. Applied to the DELTA off the live head, so a yaw the head does not own
        // (a rotation teleport, the player's own mouse) is carried rather than snapped.
        // See GcdQuantizer.
        float gcd = mouseQuantum();
        appliedYaw = GcdQuantizer.quantise(mc.player.getYRot(), appliedYaw, gcd);
        appliedPitch = GcdQuantizer.quantise(mc.player.getXRot(), appliedPitch, gcd);

        // The last guard before the wire. A non-finite angle survives a clamp —
        // Mth.clamp is min(max(v,lo),hi) and both propagate NaN — and would go
        // straight out in the movement packet, where Grim's BadPacketsD is waiting;
        // that check is live by default and its source comment reads "// Ban.".
        // Dropping one frame of aim costs a frame; emitting the packet costs the
        // account. Re-prime so the next frame anchors on the live head.
        if (!AimSafety.isWritable(appliedYaw, appliedPitch)) {
            releaseCamera();
            return;
        }

        mc.player.setYRot(appliedYaw);
        mc.player.setXRot(appliedPitch);
        // ...and carry lastYaw/lastPitch with it. The camera does not render `yaw`; it
        // renders Mth.lerpAngleDegrees(tickProgress, lastYaw, yaw) — Camera.update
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
        mc.player.setOldRot();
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
        // The path belongs to a pass that is no longer running; keeping it would resume a
        // half-walked chain against a head that has since been driven by something else.
        sweepPathLen = 0;
        sweepPathIndex = 0;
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
        rot.followFrom(cruise, mc.player.getYRot(), mc.player.getXRot());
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
        Vec3 eyePos = mc.player.getEyePosition();

        List<Vec3> pts = scatteredAimPoints(pos, eyePos);
        Vec3 hop1;
        if (pts.isEmpty()) {
            Vec3 fallback = scanner.visibleAimPoint(pos);
            if (fallback == null) return;         // unreachable: leave the head put
            hop1 = fallback;
        } else {
            hop1 = pts.get(0);
        }

        float minP = cfg.minPitch.get().floatValue();
        float h1Yaw = yawTo(hop1, degenerateAim(pos, hop1));
        float h1Pitch = Mth.clamp(pitchTo(hop1), minP, clampMaxPitch);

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
            Vec3 hop2 = pts.get(half + rotRandom.nextInt(pts.size() - half));  // farther half
            float h2Yaw = yawTo(hop2, degenerateAim(pos, hop2));
            float h2Pitch = Mth.clamp(pitchTo(hop2), minP, clampMaxPitch);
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
    private List<Vec3> scatteredAimPoints(BlockPos pos, Vec3 eyePos) {
        List<Vec3> out = new ArrayList<>();
        if (mc.level == null || mc.player == null) return out;

        // The scatter is expressed in UNIT-CUBE coordinates, so map it through the
        // block's own outline before it becomes a point in the world. For a full cube
        // that mapping is the identity and nothing here moves. For anything smaller it
        // is the difference between aiming at the block and aiming at the air around
        // it: a skull's outline is (0.25,0,0.25)-(0.75,0.5,0.75), so the top-face
        // scatter at y+0.99 sits half a block ABOVE it and the side-face scatter at
        // x+0.99 a quarter block BESIDE it — every one of the twenty points misses.
        // The visibility test below could not catch that either, because a ray that
        // flies clear of everything counts as reaching the target (it has to: passable
        // plants have no collision at all), so all twenty were accepted and the head
        // was aimed at empty space with full confidence.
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
            if (eyePos.subtract(blockCenter).dot(normal) <= 0) continue; // face away
            if (!mc.level.getBlockState(pos.relative(dir)).isAir()) continue;      // occluded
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
     * digging down, and the pitch limits exempt them on purpose.
     *
     * <p>The question is decided by which COLUMN the block is in, never by how close the
     * aim point happens to be — see {@link AimConditioningPolicy#degenerate}, which
     * records what the distance threshold this replaced did to the head. A block's own
     * column is exactly the set of targets whose bearing can invert under the player.
     */
    public float yawTo(Vec3 pos, BlockPos block) {
        return yawTo(pos, degenerateAim(block, pos));
    }

    /**
     * As {@link #yawTo(Vec3, BlockPos)}, for callers that have already resolved the
     * column test (a per-block answer being reused across many scatter points on that
     * block's faces).
     */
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

    /** Whether {@code pos} sits in the player's own block column — half the question a
     *  bearing has to pass; see {@link #degenerateAim} for the other half. */
    public boolean ownColumn(BlockPos pos) {
        if (mc.player == null) return false;
        BlockPos feet = mc.player.blockPosition();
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
