package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import ru.smole.addon.feature.superminer.*;
import ru.smole.addon.pathfinder.ClimbProbe;

/**
 * The routeless walker: presses the keys that carry the body toward a block.
 *
 * <p>Used when there is no A* path — the initial approach, the cooldown window,
 * the post-failure fallback and the direct-reposition fast path. It knows about
 * one obstacle only: a single-block step, which it mounts by carrying the body
 * onto it. Anything taller is walked around, never jumped at.
 *
 * <p><b>Steering is quantised, not gated.</b> There used to be a gate — "until
 * the body yaw is within 30 degrees of the heading, release everything and
 * return" — and it is what made the bot pivot on the spot and only then break
 * into a run. Minecraft movement is digital: the eight WASD octants are the only
 * travel directions that exist, so picking the nearest one lets the body leave
 * immediately while the head turns at its own human pace, collapsing to plain W
 * as the turn lands. Every key write goes through {@link #pressSteer} for the
 * same reason — a head-relative key is not a valid answer to a travel-relative
 * question, and once the two can differ by 180 degrees that distinction bites.
 */
public final class Walker {

    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final MinerSettings cfg;
    private final HeadDriver head;
    private final MinerDiagnostics diag;

    // Committed step-up hop taken by the obstacle branch, and which destination its
    // attempts were spent on (a new destination is a new climb). The whole point is
    // that a hop is NOT a single-tick decision: forward has to stay held while the
    // body is airborne. See HopArc / ClimbPolicy.
    private final HopArc stepHop = new HopArc();
    private BlockPos stepHopDest = null;

    /** Grounded-tick counter that paces the sprint-jump cadence. */
    private int travelHopIndex = 0;

    public Walker(MinerSettings cfg, HeadDriver head, MinerDiagnostics diag) {
        this.cfg = cfg;
        this.head = head;
        this.diag = diag;
    }

    public void reset() {
        stepHop.reset();
        stepHopDest = null;
        travelHopIndex = 0;
    }

    /** Drop an arc left in flight by a walk that has ended, without forgetting how
     *  many hops this destination has already eaten — that count stays keyed to the
     *  destination and clears with it. */
    public void cancelHop() {
        stepHop.cancel();
    }

    public void moveToward(BlockPos target) {
        if (mc.player == null || mc.world == null || mc.options == null) return;

        BlockPos playerPos = mc.player.getBlockPos();
        double dx = target.getX() + 0.5 - mc.player.getX();
        double dz = target.getZ() + 0.5 - mc.player.getZ();
        double horizontalDist = Math.sqrt(dx * dx + dz * dz);

        // A different destination is a different climb: nothing about the hops
        // spent at the previous one applies here.
        if (!target.equals(stepHopDest)) {
            stepHopDest = target;
            stepHop.reset();
        }

        // Already close enough - use small threshold so we get close enough for mining
        if (horizontalDist < 0.5) {
            releaseTravelKeys();
            stepHop.cancel();
            return;
        }

        // Point the head at the heading via the frame driver — it turns at its own
        // human pace and the body no longer waits for it.
        float targetYaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
        head.turnTowardWalk(targetYaw, target.getY() + 1.0, horizontalDist, horizontalDist);

        // Computed BEFORE the hop and the obstacle branch, because both of those have to
        // drive the body in the direction of TRAVEL: a hop that presses plain W carries
        // the body wherever the crosshair happens to point, which after the steer change
        // is no longer the step it is trying to mount.
        float steerErr = SweepAimController.wrapDegrees(targetYaw - mc.player.getYaw());
        WalkSteerPolicy.Steer steer = WalkSteerPolicy.steer(steerErr);

        // A hop, once taken, owns the walker until the arc ends. The take-off tick
        // alone is not enough: ClimbPolicy.mountable needs onGround, which is false from
        // the very next tick, so the obstacle branch below fell through to its
        // "not mountable" half MID-AIR, released forwardKey and pressed a strafe
        // key. A jump taken from wall contact starts with ~zero horizontal
        // velocity, so with no forward air-control the body went straight up and
        // landed exactly where it left — `blocked` was true again, it jumped
        // again, and the bot bounced in front of the block until the 3s
        // no-progress clock finally abandoned the walk. That is the "stands in
        // front of a block and keeps jumping" report.
        // FLYING means the arc is still committed. LANDED clears the failure count
        // (the climb worked); FAILED counts one, so a carry that demonstrably cannot
        // mount stops being re-taken and MAX_HOP_ATTEMPTS leaves the obstacle to the
        // strafe / give-up paths. See HopArc.
        if (stepHop.advance(mc.player.isOnGround(), playerPos.getY()) == HopArc.Phase.FLYING) {
            mc.options.sprintKey.setPressed(false);
            // Sneak scales the movement input by SNEAKING_SPEED (0.3) in the
            // AIR too, which is not enough carry to clear the step.
            mc.options.sneakKey.setPressed(false);
            // Carry in the direction of TRAVEL, not of the crosshair.
            pressSteer(steer);
            mc.options.jumpKey.setPressed(mc.player.isOnGround());
            return;
        }

        // Check for obstacles IN THE DIRECTION OF TRAVEL, which is no longer the direction
        // the head faces. This probed getHorizontalFacing(), a pure function of head yaw,
        // and that was fine only while the face-before-move gate guaranteed the two agreed
        // to within 30 degrees. With octant steering the body can be travelling up to 180
        // degrees away from the crosshair — walking away from a face it is still looking
        // at is the single most common transition a miner makes — so the head-derived
        // probe both misses the block the body is actually walking into and can latch a
        // 12-tick forward+jump commitment against a wall off to one side.
        Direction travelDir = Direction.fromHorizontalDegrees(targetYaw);
        BlockPos inFront = playerPos.offset(travelDir);
        BlockState frontState = mc.world.getBlockState(inFront);
        boolean blocked = (!frontState.isAir() && frontState.isSolidBlock(mc.world, inFront))
            || mc.player.horizontalCollision;

        if (blocked) {
            mc.options.sprintKey.setPressed(false);
            mc.options.backKey.setPressed(false);

            // A single-block step is the ONLY obstacle this walker can clear, and
            // only by carrying the body onto it: forward held THROUGH the jump, no
            // strafe. The old branch released forwardKey and pressed the strafe keys
            // BEFORE pressing jump, so the hop went straight up / sideways and landed
            // exactly where it started; `blocked` was still true next tick, so it
            // fired again — the "starts jumping and hangs" loop, at 0 BPS for as long
            // as the target stayed nominated. Anything taller than one block is not
            // mountable at all and must not be jumped at: see ClimbPolicy.
            //
            // The face is MEASURED, not assumed. This used to derive the rise from
            // `!frontState.isAir()`, i.e. "the cell in front is not air, so it must be
            // a one-block step" — which reads a torch or a plant in the travel column
            // as a step (and takes a pointless hop at it whenever a wall off to one
            // side has set horizontalCollision), and reads a torch sitting on TOP of a
            // real step as "landing blocked" and refuses a legal hop. ClimbProbe is
            // also what PathExecutor and the travel gait now ask, so all three jump
            // drivers answer to one model instead of one of the three.
            ClimbProbe.Ahead ahead = ClimbProbe.probe(mc.world, playerPos, travelDir);
            if (cfg.allowJump.get()
                    && ClimbPolicy.climbHop(ahead.rise(), ahead.landingClear(),
                        ahead.headroomClear(), mc.player.isOnGround(), stepHop.attempts())) {
                stepHop.takeOff(playerPos.getY());
                diag.hopTaken();
                mc.options.sneakKey.setPressed(false);
                // Carry the body onto the step along the TRAVEL heading. Plain W would
                // carry it wherever the crosshair points, which is no longer the same
                // thing and would take the hop past the step instead of onto it.
                pressSteer(steer);
                mc.options.jumpKey.setPressed(true);
                return;
            }
            if (mc.player.isOnGround() && ahead.tooTall()) diag.hopRefused(inFront);

            // Not mountable — a real wall, a step with a ceiling over it, or a bare
            // corner collision. Go around it; a jump here cannot change the outcome and
            // only reads as a bot bouncing in place.
            mc.options.jumpKey.setPressed(false);

            // The ways around are the two cells perpendicular to TRAVEL — that is the
            // direction the body is pressed against. Pick one as a world DIRECTION and
            // convert it to keys through the same octant quantiser everything else uses;
            // pressing the strafe key directly would be a head-relative answer to a
            // travel-relative question, and the two no longer agree.
            Direction leftOfTravel = travelDir.rotateYCounterclockwise();
            Direction rightOfTravel = travelDir.rotateYClockwise();
            boolean leftOpen = sideStepOpen(playerPos.offset(leftOfTravel));
            boolean rightOpen = sideStepOpen(playerPos.offset(rightOfTravel));

            Direction detour;
            if (leftOpen && !rightOpen) detour = leftOfTravel;
            else if (rightOpen && !leftOpen) detour = rightOfTravel;
            else if (leftOpen) detour = (System.currentTimeMillis() / 500) % 2 == 0
                ? leftOfTravel : rightOfTravel;
            else detour = travelDir.getOpposite();   // boxed in: back off the way we came

            float detourYaw = WalkSteerPolicy.bearingOf(detour.getOffsetX(), detour.getOffsetZ());
            pressSteer(WalkSteerPolicy.steer(
                SweepAimController.wrapDegrees(detourYaw - mc.player.getYaw())));
            return;
        }

        // Travel: the steered key combination plus the gait that decides how fast to
        // cover the ground. Distance is to THIS target — the simple walker has no route,
        // so the target is the destination.
        TravelGaitPolicy.Gait gait = travelGait(horizontalDist, steerErr);
        pressSteer(steer);
        mc.options.sprintKey.setPressed(steer.sprintOk() && gait.sprint());
        mc.options.jumpKey.setPressed(gait.jump());

        // Sneak if configured — but never through a hop. Sneaking scales the movement
        // input by 0.3 in the AIR too, so a sneaked jump has no carry.
        if (cfg.useSneak.get()) {
            mc.options.sneakKey.setPressed(!gait.jump() && mc.player.isOnGround());
        }
    }

    /**
     * The travel gait for this tick: whether to sprint, and whether to take a
     * sprint-jump. Also advances the hop cadence counter, which is why it must be
     * called once per movement tick and not speculatively.
     *
     * @param distToDestination horizontal blocks to the END of the trip
     * @param steerErrDeg       signed travel-bearing minus body-yaw error
     */
    public TravelGaitPolicy.Gait travelGait(double distToDestination, float steerErrDeg) {
        boolean onGround = mc.player.isOnGround();
        // One probe, both answers: the ceiling over the take-off and the face the hop
        // would be launched AT. horizontalCollision only speaks once the body has
        // already touched something, so with no look-ahead the gait sprint-jumped
        // straight into a two-block face it had not reached yet, landed short, and did
        // it again on every landing all the way in. The bearing is body yaw plus the
        // steering error, which is the direction of TRAVEL by construction in both
        // callers (moveToward measures it against targetYaw, the executor against the
        // waypoint bearing).
        ClimbProbe.Ahead ahead = ClimbProbe.probe(mc.world, mc.player.getBlockPos(),
            Direction.fromHorizontalDegrees(mc.player.getYaw() + steerErrDeg));
        double hopDist = cfg.sprintJumpDistance.get();
        // Advance the cadence on every grounded tick where a hop is even on the table, so
        // the one-in-five suppression costs a single tick of ground contact rather than
        // latching the hop off for good.
        if (onGround && hopDist > 0 && distToDestination > hopDist) travelHopIndex++;
        // `sneaking` is FALSE, not the live key state, and that is deliberate: both callers
        // write the sneak key as `!gait.jump()` from THIS decision, so reading it back here
        // closes a one-way latch — a single tick that declines the hop presses sneak, sneak
        // then vetoes the hop, which presses sneak again, and travel hopping is dead for the
        // rest of the walk. The honest input is "will we be sneaking during the hop", and
        // the answer is no, because taking one releases it.
        //
        // This used to read the live key whenever use-sneak was OFF, which is the default —
        // so any sneak the player (or another module) left held silently killed travel
        // hopping for the whole session, in exactly the configuration most people run.
        return TravelGaitPolicy.decide(distToDestination, steerErrDeg, onGround,
            ahead.headroomClear(), mc.player.horizontalCollision, ahead.tooTall(), false,
            cfg.allowSprint.get(), cfg.allowJump.get(), hopDist, travelHopIndex);
    }

    /** Apply a steer decision to the four movement keys. The single place they are
     *  written from a {@link WalkSteerPolicy.Steer}, so no caller can press a
     *  head-relative key in answer to a travel-relative question. */
    private void pressSteer(WalkSteerPolicy.Steer s) {
        if (mc.options == null) return;
        mc.options.forwardKey.setPressed(s.forward());
        mc.options.backKey.setPressed(s.back());
        mc.options.leftKey.setPressed(s.strafe() < 0);
        mc.options.rightKey.setPressed(s.strafe() > 0);
    }

    /** Whether the 1x2 body slot at {@code pos} is clear enough to sidestep into. */
    private boolean sideStepOpen(BlockPos pos) {
        return mc.world != null
            && mc.world.getBlockState(pos).isAir()
            && mc.world.getBlockState(pos.up()).isAir();
    }

    /** Release every travel key. Used by the paths that stop moving mid-approach —
     *  they used to release forward/jump/sprint but leave a strafe key from the
     *  obstacle sidestep pressed, so the body crabbed sideways for the whole turn. */
    public void releaseTravelKeys() {
        if (mc.options == null) return;
        mc.options.forwardKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
        mc.options.jumpKey.setPressed(false);
        mc.options.sprintKey.setPressed(false);
    }

    /** Let go of everything the server can see. */
    public void releaseAllKeys() {
        if (mc.options == null) return;
        mc.options.jumpKey.setPressed(false);
        mc.options.sneakKey.setPressed(false);
        mc.options.forwardKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
        mc.options.sprintKey.setPressed(false);
        mc.options.attackKey.setPressed(false);
    }

    public boolean isPlayerMoving() {
        if (mc.options == null) return false;
        return mc.options.forwardKey.isPressed() || mc.options.backKey.isPressed()
            || mc.options.leftKey.isPressed() || mc.options.rightKey.isPressed();
    }
}
