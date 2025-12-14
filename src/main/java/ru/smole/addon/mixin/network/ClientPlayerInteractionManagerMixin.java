package ru.smole.addon.mixin.network;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import lombok.val;
import meteordevelopment.meteorclient.systems.modules.Modules;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.network.ClientPlayerInteractionManager;
import net.minecraft.client.network.SequencedPacketCreator;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3i;
import net.minecraft.world.GameMode;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.smole.addon.feature.BetterMine;

@Mixin(ClientPlayerInteractionManager.class)
public abstract class ClientPlayerInteractionManagerMixin {

    @Shadow
    @Final
    private MinecraftClient client;

    @Shadow
    private GameMode gameMode;

    @Shadow
    protected abstract void sendSequencedPacket(ClientWorld world, SequencedPacketCreator packetCreator);

    @Shadow
    public abstract boolean breakBlock(BlockPos pos);

    @Shadow
    private int blockBreakingCooldown;

    @Shadow
    private boolean breakingBlock;

    @Shadow
    protected abstract boolean isCurrentlyBreaking(BlockPos pos);

    @Shadow
    @Final
    private ClientPlayNetworkHandler networkHandler;

    @Shadow
    private float currentBreakingProgress;

    @Shadow
    private BlockPos currentBreakingPos;

    @Shadow
    private ItemStack selectedStack;

    @Shadow
    private float blockBreakingSoundCooldown;

    @Shadow
    public abstract int getBlockBreakingProgress();

    @Inject(method = "attackBlock", at = @At(value = "HEAD"), cancellable = true)
    private void attackBlock(BlockPos pos, Direction direction, CallbackInfoReturnable<Boolean> cir) {
        cir.cancel();
        if (this.client.player.isBlockBreakingRestricted(this.client.world, pos, this.gameMode)) {
            cir.setReturnValue(false);
        } else if (!this.client.world.getWorldBorder().contains(pos)) {
            cir.setReturnValue(false);
        } else {
            BlockState blockState;
            if (this.gameMode.isCreative()) {
                blockState = this.client.world.getBlockState(pos);
                this.client.getTutorialManager().onBlockBreaking(this.client.world, pos, blockState, 1.0F);
                this.sendSequencedPacket(this.client.world, (sequence) -> {
                    this.breakBlock(pos);
                    return new PlayerActionC2SPacket(PlayerActionC2SPacket.Action.START_DESTROY_BLOCK, pos, direction, sequence);
                });
                this.blockBreakingCooldown = 5;
            } else if (!this.breakingBlock || !this.isCurrentlyBreaking(pos)) {
                if (this.breakingBlock) {
                    this.networkHandler.sendPacket(new PlayerActionC2SPacket(PlayerActionC2SPacket.Action.ABORT_DESTROY_BLOCK, this.currentBreakingPos, direction));
                }

                blockState = this.client.world.getBlockState(pos);
                this.client.getTutorialManager().onBlockBreaking(this.client.world, pos, blockState, 0.0F);
                this.sendSequencedPacket(this.client.world, (sequence) -> {
                    boolean bl = !blockState.isAir();
                    if (bl && this.currentBreakingProgress == 0.0F) {
                        blockState.onBlockBreakStart(this.client.world, pos, this.client.player);
                    }

                    if (bl && blockState.calcBlockBreakingDelta(this.client.player,
                            this.client.player.getEntityWorld(), pos) >= 1.0F) {
                        val betterMine = Modules.get().get(BetterMine.class);


                        if (betterMine.isActive() && betterMine.blocks.get() > 0 && ThreadLocalRandom.current().nextDouble() <= betterMine.chance.get()) {
                            this.getReachBlocks().stream().filter((blockPos) -> {
                                BlockState state = client.world.getBlockState(blockPos);
                                return state.getBlock().getHardness() > -1.0F && !state.isLiquid() && !state.isAir() && !blockPos.equals(pos);
                            }).limit(betterMine.blocks.get()).forEach(next -> {
                                BlockState nextBlock = this.client.world.getBlockState(next);
                                float breakingDelta = nextBlock.calcBlockBreakingDelta(this.client.player, this.client.world, next);
                                if (breakingDelta >= 1.0F) {
                                    if (betterMine.starting.get()) this.client.getNetworkHandler().sendPacket(new PlayerActionC2SPacket(PlayerActionC2SPacket.Action.START_DESTROY_BLOCK, next, Direction.UP));
                                    this.client.getNetworkHandler().sendPacket(new PlayerActionC2SPacket(PlayerActionC2SPacket.Action.STOP_DESTROY_BLOCK, next, Direction.UP));
                                    this.client.world.setBlockBreakingInfo(this.client.player.getId(), next, 9);
                                }
                            });
                        }
                        this.breakBlock(pos);
                    } else {
                        this.breakingBlock = true;
                        this.currentBreakingPos = pos;
                        this.selectedStack = this.client.player.getMainHandStack();
                        this.currentBreakingProgress = 0.0F;
                        this.blockBreakingSoundCooldown = 0.0F;
                        this.client.world.setBlockBreakingInfo(this.client.player.getId(), this.currentBreakingPos, this.getBlockBreakingProgress());
                    }

                    return new PlayerActionC2SPacket(PlayerActionC2SPacket.Action.START_DESTROY_BLOCK, pos, direction, sequence);
                });
            }

            cir.setReturnValue(true);
        }
    }

    private Set<BlockPos> getReachBlocks() {
        val blockPos = new HashSet<BlockPos>();
        val reach = this.client.player.getAttributeBaseValue(EntityAttributes.BLOCK_INTERACTION_RANGE);
        val tickDelta = this.client.getRenderTickCounter().getTickProgress(true);
        var cameraPos = this.client.getCameraEntity().getCameraPosVec(tickDelta);
        val rotation = client.player.getRotationVec(tickDelta);
        val reachPos = cameraPos.add(rotation.x * reach, rotation.y * reach, rotation.z * reach);
        val decreasedRotation = rotation.multiply(0.1);
        while ((int) cameraPos.distanceTo(reachPos) != 0) {
            cameraPos = cameraPos.add(decreasedRotation);
            blockPos.add(new BlockPos(new Vec3i((int) Math.floor(cameraPos.x), (int) Math.floor(cameraPos.y), (int) Math.floor(cameraPos.z))));
        }
        blockPos.add(new BlockPos(new Vec3i((int) Math.floor(reachPos.x), (int) Math.floor(reachPos.y), (int) Math.floor(reachPos.z))));
        return new HashSet<>(blockPos);
    }
}
