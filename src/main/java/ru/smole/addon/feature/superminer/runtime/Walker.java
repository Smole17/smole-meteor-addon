package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import ru.smole.addon.feature.superminer.*;
import ru.smole.addon.pathfinder.ClimbProbe;

public final class Walker {

    private final Minecraft mc = Minecraft.getInstance();
    private final MinerSettings cfg;
    private final HeadDriver head;
    private final MinerDiagnostics diag;

    private final HopArc stepHop = new HopArc();
    private BlockPos stepHopDest = null;

    public static final double ARRIVED_HORIZ_DIST = 0.5;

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

    public void cancelHop() {
        stepHop.cancel();
    }

    public void moveToward(BlockPos target) {
        if (mc.player == null || mc.level == null || mc.options == null) return;

        BlockPos playerPos = mc.player.blockPosition();
        double dx = target.getX() + 0.5 - mc.player.getX();
        double dz = target.getZ() + 0.5 - mc.player.getZ();
        double horizontalDist = Math.sqrt(dx * dx + dz * dz);

        if (!target.equals(stepHopDest)) {
            stepHopDest = target;
            stepHop.reset();
        }

        if (horizontalDist < ARRIVED_HORIZ_DIST) {
            releaseTravelKeys();
            stepHop.cancel();
            return;
        }

        float targetYaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
        head.turnTowardWalk(targetYaw, target.getY() + 1.0, horizontalDist, horizontalDist);

        float steerErr = SweepAimController.wrapDegrees(
            targetYaw - ServerAim.yaw(mc.player.getYRot()));
        WalkSteerPolicy.Steer steer = WalkSteerPolicy.steer(steerErr);

        if (stepHop.advance(mc.player.onGround(), playerPos.getY()) == HopArc.Phase.FLYING) {
            mc.options.keySprint.setDown(false);
            mc.options.keyShift.setDown(false);
            pressSteer(steer);
            mc.options.keyJump.setDown(mc.player.onGround());
            return;
        }

        Direction travelDir = Direction.fromYRot(targetYaw);
        BlockPos inFront = playerPos.relative(travelDir);
        BlockState frontState = mc.level.getBlockState(inFront);
        boolean blocked = (!frontState.isAir() && frontState.isRedstoneConductor(mc.level, inFront))
            || mc.player.horizontalCollision;

        if (blocked) {
            mc.options.keySprint.setDown(false);
            mc.options.keyDown.setDown(false);

            ClimbProbe.Ahead ahead = ClimbProbe.probe(mc.level, playerPos, travelDir);
            if (cfg.allowJump.get()
                    && ClimbPolicy.climbHop(ahead.rise(), ahead.landingClear(),
                        ahead.headroomClear(), mc.player.onGround(), stepHop.attempts())) {
                stepHop.takeOff(playerPos.getY());
                diag.hopTaken();
                mc.options.keyShift.setDown(false);
                pressSteer(steer);
                mc.options.keyJump.setDown(true);
                return;
            }
            if (mc.player.onGround() && ahead.tooTall()) diag.hopRefused(inFront);

            mc.options.keyJump.setDown(false);

            Direction leftOfTravel = travelDir.getCounterClockWise();
            Direction rightOfTravel = travelDir.getClockWise();
            boolean leftOpen = sideStepOpen(playerPos.relative(leftOfTravel));
            boolean rightOpen = sideStepOpen(playerPos.relative(rightOfTravel));

            Direction detour;
            if (leftOpen && !rightOpen) detour = leftOfTravel;
            else if (rightOpen && !leftOpen) detour = rightOfTravel;
            else if (leftOpen) detour = (System.currentTimeMillis() / 500) % 2 == 0
                ? leftOfTravel : rightOfTravel;
            else detour = travelDir.getOpposite();

            float detourYaw = WalkSteerPolicy.bearingOf(detour.getStepX(), detour.getStepZ());
            pressSteer(WalkSteerPolicy.steer(
                SweepAimController.wrapDegrees(detourYaw - ServerAim.yaw(mc.player.getYRot()))));
            return;
        }

        TravelGaitPolicy.Gait gait = travelGait(horizontalDist, steerErr);
        pressSteer(steer);
        mc.options.keySprint.setDown(steer.sprintOk() && gait.sprint());
        mc.options.keyJump.setDown(gait.jump());

        if (cfg.useSneak.get()) {
            mc.options.keyShift.setDown(!gait.jump() && mc.player.onGround());
        }
    }

    public TravelGaitPolicy.Gait travelGait(double distToDestination, float steerErrDeg) {
        boolean onGround = mc.player.onGround();
        ClimbProbe.Ahead ahead = ClimbProbe.probe(mc.level, mc.player.blockPosition(),
            Direction.fromYRot(ServerAim.yaw(mc.player.getYRot()) + steerErrDeg));
        double hopDist = SPRINT_JUMP_DISTANCE;
        if (onGround && hopDist > 0 && distToDestination > hopDist) travelHopIndex++;
        return TravelGaitPolicy.decide(distToDestination, steerErrDeg, onGround,
            ahead.headroomClear(), mc.player.horizontalCollision, ahead.tooTall(), false,
            cfg.allowSprint.get(), cfg.allowJump.get(), hopDist, travelHopIndex);
    }

    private void pressSteer(WalkSteerPolicy.Steer s) {
        if (mc.options == null) return;
        mc.options.keyUp.setDown(s.forward());
        mc.options.keyDown.setDown(s.back());
        mc.options.keyLeft.setDown(s.strafe() < 0);
        mc.options.keyRight.setDown(s.strafe() > 0);
    }

    private boolean sideStepOpen(BlockPos pos) {
        return mc.level != null
            && mc.level.getBlockState(pos).isAir()
            && mc.level.getBlockState(pos.above()).isAir();
    }

    public void releaseTravelKeys() {
        if (mc.options == null) return;
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keyJump.setDown(false);
        mc.options.keySprint.setDown(false);
    }

    /** Was a setting. Distance from the target at which a sprint may become a jump. */
    private static final double SPRINT_JUMP_DISTANCE = 6.0;

    public void releaseAllKeys() {
        if (mc.options == null) return;
        mc.options.keyJump.setDown(false);
        mc.options.keyShift.setDown(false);
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keySprint.setDown(false);
        mc.options.keyAttack.setDown(false);
    }

    public boolean isPlayerMoving() {
        if (mc.options == null) return false;
        return mc.options.keyUp.isDown() || mc.options.keyDown.isDown()
            || mc.options.keyLeft.isDown() || mc.options.keyRight.isDown();
    }
}
