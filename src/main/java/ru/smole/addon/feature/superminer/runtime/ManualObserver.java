package ru.smole.addon.feature.superminer.runtime;

import meteordevelopment.meteorclient.utils.player.ChatUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import ru.smole.addon.feature.superminer.BreakGatePolicy;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

public final class ManualObserver {

    private final Minecraft mc = Minecraft.getInstance();

    private long winStartMs = 0;
    private int ticks = 0, attackHeldTicks = 0, movingTicks = 0, onBlockTicks = 0;
    private int broke = 0;
    private BlockPos lastCrosshair = null;
    private double headTravelDeg = 0;
    private float lastYaw = 0, lastPitch = 0;
    private boolean haveLast = false;

    private int deadOnBlockTicks = 0, deadOnAirTicks = 0;
    private final Map<String, Integer> deadTypes = new HashMap<>();
    private int headStillTicks = 0, headGlideTicks = 0, headSnapTicks = 0;
    private double unwrappedYaw = 0, yawMin = 0, yawMax = 0;
    private float pitchMin = 0, pitchMax = 0;
    private boolean havePitchRange = false;
    private double travelled = 0, lastX = 0, lastZ = 0;
    private boolean haveLastPos = false;
    private int sprintTicks = 0, airTicks = 0, takeoffs = 0, jumpTicks = 0;
    private boolean wasOnGround = true;
    private double startY = Double.NaN, endY = Double.NaN, yMin = 0, yMax = 0;
    private boolean haveYRange = false;
    private final int[] shapeDy = new int[4];
    private final Set<Long> shapeColumns = new HashSet<>();
    private double breakDistSum = 0;
    private int breakDistN = 0;
    private int crosshairChanges = 0;

    public void reset() {
        winStartMs = 0;
        haveLast = false;
        haveLastPos = false;
        wasOnGround = true;
        lastCrosshair = null;
        ticks = attackHeldTicks = movingTicks = onBlockTicks = broke = 0;
        headTravelDeg = 0;
        clearWindow();
    }

    private void clearWindow() {
        deadOnBlockTicks = deadOnAirTicks = 0;
        deadTypes.clear();
        headStillTicks = headGlideTicks = headSnapTicks = 0;
        unwrappedYaw = yawMin = yawMax = 0;
        havePitchRange = false;
        travelled = 0;
        sprintTicks = airTicks = takeoffs = jumpTicks = 0;
        startY = endY = Double.NaN;
        haveYRange = false;
        Arrays.fill(shapeDy, 0);
        shapeColumns.clear();
        breakDistSum = 0;
        breakDistN = 0;
        crosshairChanges = 0;
    }

    public void tick() {
        if (mc.options == null || mc.player == null || mc.level == null) return;
        long now = MinerClock.nowMs();
        if (winStartMs == 0) {
            winStartMs = now;
            lastYaw = mc.player.getYRot();
            lastPitch = mc.player.getXRot();
            haveLast = true;
        }
        ticks++;
        boolean attackHeld = mc.options.keyAttack.isDown();
        if (attackHeld) attackHeldTicks++;
        if (isPlayerMoving()) movingTicks++;
        if (mc.options.keySprint.isDown() || mc.player.isSprinting()) sprintTicks++;
        if (mc.options.keyJump.isDown()) jumpTicks++;

        boolean onGround = mc.player.onGround();
        if (!onGround) airTicks++;
        if (wasOnGround && !onGround) takeoffs++;
        wasOnGround = onGround;

        double py = mc.player.getY();
        if (Double.isNaN(startY)) startY = py;
        endY = py;
        if (!haveYRange) {
            yMin = yMax = py;
            haveYRange = true;
        } else {
            yMin = Math.min(yMin, py);
            yMax = Math.max(yMax, py);
        }

        double px = mc.player.getX(), pz = mc.player.getZ();
        if (haveLastPos) travelled += Math.hypot(px - lastX, pz - lastZ);
        lastX = px;
        lastZ = pz;
        haveLastPos = true;

        float y = mc.player.getYRot(), p = mc.player.getXRot();
        if (haveLast) {
            float dy = Mth.wrapDegrees(y - lastYaw);
            float dp = p - lastPitch;
            double step = Math.hypot(dy, dp);
            headTravelDeg += step;
            if (step < MinerDiagnostics.HEAD_STILL_DEG) headStillTicks++;
            else if (step > MinerDiagnostics.HEAD_SNAP_DEG) headSnapTicks++;
            else headGlideTicks++;
            unwrappedYaw += dy;
            yawMin = Math.min(yawMin, unwrappedYaw);
            yawMax = Math.max(yawMax, unwrappedYaw);
        }
        if (!havePitchRange) {
            pitchMin = pitchMax = p;
            havePitchRange = true;
        } else {
            pitchMin = Math.min(pitchMin, p);
            pitchMax = Math.max(pitchMax, p);
        }
        lastYaw = y;
        lastPitch = p;
        haveLast = true;

        BlockPos cross = null;
        if (mc.hitResult != null && mc.hitResult.getType() == HitResult.Type.BLOCK) {
            cross = ((BlockHitResult) mc.hitResult).getBlockPos();
            onBlockTicks++;
        }
        if (cross != null && !cross.equals(lastCrosshair)) crosshairChanges++;

        boolean brokeThisTick = lastCrosshair != null && !lastCrosshair.equals(cross)
            && mc.level.getBlockState(lastCrosshair).isAir();
        if (brokeThisTick) {
            broke++;
            BlockPos feet = mc.player.blockPosition();
            int dx = lastCrosshair.getX() - feet.getX();
            int dy = lastCrosshair.getY() - feet.getY();
            int dz = lastCrosshair.getZ() - feet.getZ();
            shapeDy[dy < 0 ? 0 : dy >= 2 ? 3 : dy + 1]++;
            shapeColumns.add((((long) dx) << 32) ^ (dz & 0xffffffffL));
            breakDistSum += Math.sqrt((double) dx * dx + (double) dy * dy + (double) dz * dz);
            breakDistN++;
        } else if (attackHeld) {
            if (cross != null) {
                deadOnBlockTicks++;
                String id = BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(cross).getBlock()).toString();
                deadTypes.merge(id, 1, Integer::sum);
            } else {
                deadOnAirTicks++;
            }
        }
        lastCrosshair = cross;

        long elapsed = now - winStartMs;
        if (elapsed < 1000) return;

        double bps = broke * 1000.0 / elapsed;
        double headDegPerSec = headTravelDeg * 1000.0 / elapsed;
        int held = ticks > 0 ? attackHeldTicks * 100 / ticks : 0;
        int moving = ticks > 0 ? movingTicks * 100 / ticks : 0;
        int onBlock = ticks > 0 ? onBlockTicks * 100 / ticks : 0;
        int sprintPct = ticks > 0 ? sprintTicks * 100 / ticks : 0;
        int airPct = ticks > 0 ? airTicks * 100 / ticks : 0;
        double speed = travelled * 1000.0 / elapsed;
        double meanDist = breakDistN > 0 ? breakDistSum / breakDistN : 0;
        double dY = (Double.isNaN(startY) || Double.isNaN(endY)) ? 0 : endY - startY;
        double yRange = haveYRange ? yMax - yMin : 0;
        ChatUtils.info("[SM observe %.1fs] YOU: %.1f BPS | attack-held %d%% | head %.0f deg/s | "
                + "moving %d%% | crosshair-on-block %d%% | ticks %d "
                + "| hd %d/%d/%d | yaw %.0f pitch %.0f..%.0f "
                + "| spd %.1f b/s sprint %d%% | air %d%% jmp %d takeoff %d dY %+.1f Yrng %.1f "
                + "| shape %dcol dy %d/%d/%d/%d dist %.1f | tgt %d "
                + "| dead blk %d air %d%s",
            elapsed / 1000.0, bps, held, headDegPerSec, moving, onBlock, ticks,
            headStillTicks, headGlideTicks, headSnapTicks,
            yawMax - yawMin, pitchMin, pitchMax,
            speed, sprintPct, airPct, jumpTicks, takeoffs, dY, yRange,
            shapeColumns.size(), shapeDy[0], shapeDy[1], shapeDy[2], shapeDy[3], meanDist,
            crosshairChanges,
            deadOnBlockTicks, deadOnAirTicks, BreakGatePolicy.typeTally(deadTypes));

        winStartMs = now;
        ticks = attackHeldTicks = movingTicks = onBlockTicks = 0;
        broke = 0;
        headTravelDeg = 0;
        clearWindow();
    }

    private boolean isPlayerMoving() {
        if (mc.options == null) return false;
        return mc.options.keyUp.isDown() || mc.options.keyDown.isDown()
            || mc.options.keyLeft.isDown() || mc.options.keyRight.isDown();
    }
}
