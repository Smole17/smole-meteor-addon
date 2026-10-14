package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.BlockHitResult;
import ru.smole.addon.feature.superminer.SilentBreakPolicy;
import ru.smole.addon.util.Swing;

/**
 * Breaks the miner's target without the crosshair being on it.
 *
 * <p>In Silent nothing writes the player, so {@code mc.hitResult} follows the human's
 * camera and vanilla's attack key would break whatever THEY are looking at. The position
 * and face come from {@link BlockScanner#getAimHit()} instead, and the game mode is driven
 * directly — which keeps client-side prediction, destroy progress, sounds, the addon's own
 * {@code ClientPlayerInteractionManagerMixin} (so BetterMine still fires) and every packet
 * that passes {@code DigPacketFilter}.
 *
 * <p>The body mirrors 26.3 {@code Minecraft.continueAttack} deliberately, swing included:
 * a dig stream without swings is not the stream Grim was measured against. (26.3 dropped
 * the client-side {@code addBreakingBlockEffect} call; the crack particles now come from
 * the server's destroy-progress level events.)
 */
public final class SilentBreaker {

    private final Minecraft mc = Minecraft.getInstance();
    private final BlockScanner scanner;

    public SilentBreaker(BlockScanner scanner) {
        this.scanner = scanner;
    }

    /** True while a grind this breaker started is still in flight. */
    public boolean destroying() {
        return mc.gameMode != null && mc.gameMode.isDestroying();
    }

    public void drive(boolean shouldBreak) {
        if (mc.player == null || mc.level == null || mc.gameMode == null) return;

        BlockHitResult hit = scanner.getAimHit();
        boolean haveTarget = hit != null && !mc.level.getBlockState(hit.getBlockPos()).isAir();

        switch (SilentBreakPolicy.decide(shouldBreak, haveTarget, destroying())) {
            case DRIVE -> {
                BlockPos pos = hit.getBlockPos();
                Direction face = hit.getDirection();
                if (mc.gameMode.continueDestroyBlock(pos, face)) Swing.mainHand(mc);
            }
            case ABORT -> mc.gameMode.stopDestroyBlock();
            case IDLE -> { }
        }
    }

    /** Stop a grind outright — the miner standing down, or the module going off. */
    public void abort() {
        if (mc.gameMode != null && destroying()) mc.gameMode.stopDestroyBlock();
    }
}
