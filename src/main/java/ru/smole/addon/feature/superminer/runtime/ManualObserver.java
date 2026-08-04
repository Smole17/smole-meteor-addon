package ru.smole.addon.feature.superminer.runtime;

import meteordevelopment.meteorclient.utils.player.ChatUtils;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;

/**
 * Observation mode: SuperMiner controls nothing; it just measures the player
 * mining by hand and prints one line/second so the manual technique (that hits
 * ~20 BPS) can be captured and compared to the bot.
 *
 * <p>Tracks blocks/sec (a block the crosshair was on last tick that is now air),
 * attack-key hold % (is LMB held continuously?), head turn speed (deg/s the
 * player sweeps), walk %, and crosshair-on-block %.
 *
 * <p>Self-contained on purpose: it reads the live player only, touches none of
 * the miner's own state, and must never write an input. The whole value of the
 * mode is that it is a measurement of a human, uncontaminated by the bot.
 */
public final class ManualObserver {

    private final MinecraftClient mc = MinecraftClient.getInstance();

    private long winStartMs = 0;
    private int ticks = 0, attackHeldTicks = 0, movingTicks = 0, onBlockTicks = 0;
    private int broke = 0;
    private BlockPos lastCrosshair = null;
    private double headTravelDeg = 0;
    private float lastYaw = 0, lastPitch = 0;
    private boolean haveLast = false;

    public void reset() {
        winStartMs = 0;
        haveLast = false;
        lastCrosshair = null;
        ticks = attackHeldTicks = movingTicks = onBlockTicks = broke = 0;
        headTravelDeg = 0;
    }

    public void tick() {
        if (mc.options == null || mc.player == null || mc.world == null) return;
        long now = MinerClock.nowMs();
        if (winStartMs == 0) {
            winStartMs = now;
            lastYaw = mc.player.getYaw();
            lastPitch = mc.player.getPitch();
            haveLast = true;
        }
        ticks++;
        if (mc.options.attackKey.isPressed()) attackHeldTicks++;
        if (isPlayerMoving()) movingTicks++;

        // Head sweep speed from the player's real look.
        float y = mc.player.getYaw(), p = mc.player.getPitch();
        if (haveLast) {
            float dy = MathHelper.wrapDegrees(y - lastYaw);
            float dp = p - lastPitch;
            headTravelDeg += Math.hypot(dy, dp);
        }
        lastYaw = y;
        lastPitch = p;
        haveLast = true;

        // The block the player's crosshair (vanilla pick) rests on, and breaks.
        BlockPos cross = null;
        if (mc.crosshairTarget != null && mc.crosshairTarget.getType() == HitResult.Type.BLOCK) {
            cross = ((BlockHitResult) mc.crosshairTarget).getBlockPos();
            onBlockTicks++;
        }
        if (lastCrosshair != null && !lastCrosshair.equals(cross)
                && mc.world.getBlockState(lastCrosshair).isAir()) {
            broke++;
        }
        lastCrosshair = cross;

        long elapsed = now - winStartMs;
        if (elapsed < 1000) return;

        double bps = broke * 1000.0 / elapsed;
        double headDegPerSec = headTravelDeg * 1000.0 / elapsed;
        int held = ticks > 0 ? attackHeldTicks * 100 / ticks : 0;
        int moving = ticks > 0 ? movingTicks * 100 / ticks : 0;
        int onBlock = ticks > 0 ? onBlockTicks * 100 / ticks : 0;
        ChatUtils.info("[SM observe %.1fs] YOU: %.1f BPS | attack-held %d%% | head %.0f deg/s | "
                + "moving %d%% | crosshair-on-block %d%% | ticks %d",
            elapsed / 1000.0, bps, held, headDegPerSec, moving, onBlock, ticks);

        winStartMs = now;
        ticks = attackHeldTicks = movingTicks = onBlockTicks = 0;
        broke = 0;
        headTravelDeg = 0;
    }

    private boolean isPlayerMoving() {
        if (mc.options == null) return false;
        return mc.options.forwardKey.isPressed() || mc.options.backKey.isPressed()
            || mc.options.leftKey.isPressed() || mc.options.rightKey.isPressed();
    }
}
