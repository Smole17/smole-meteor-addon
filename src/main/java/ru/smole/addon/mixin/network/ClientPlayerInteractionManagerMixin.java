package ru.smole.addon.mixin.network;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import lombok.val;
import meteordevelopment.meteorclient.systems.modules.Modules;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.multiplayer.prediction.PredictiveAction;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.GameType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.smole.addon.feature.BetterMine;

/**
 * Reimplements {@code startDestroyBlock} so BetterMine can break the neighbouring blocks
 * that come free with an instant-mine hit.
 *
 * <p><b>Shadows must use official 26.2 names.</b> 26.x ships unobfuscated and this addon
 * builds without a refmap, so Mixin matches {@code @Shadow} members against the target
 * class by their literal name. javac never validates those names — a shadow declaration is
 * self-contained — so a stale yarn name compiles cleanly and only fails when the target
 * class is first loaded, i.e. on world join:
 *
 * <pre>
 * InvalidMixinException: @Shadow method sendSequencedPacket(...) in
 *   smole-addon.json:network.ClientPlayerInteractionManagerMixin was not located in
 *   the target class net.minecraft.client.multiplayer.MultiPlayerGameMode. No refMap loaded.
 * </pre>
 *
 * <p>The 26.2 renames applied here: {@code client} → {@code minecraft},
 * {@code gameMode} → {@code localPlayerMode}, {@code sendSequencedPacket} →
 * {@code startPrediction}, {@code breakBlock} → {@code destroyBlock},
 * {@code blockBreakingCooldown} → {@code destroyDelay}, {@code breakingBlock} →
 * {@code isDestroying}, {@code isCurrentlyBreaking} → {@code sameDestroyTarget},
 * {@code networkHandler} → {@code connection}, {@code currentBreakingProgress} →
 * {@code destroyProgress}, {@code currentBreakingPos} → {@code destroyBlockPos},
 * {@code selectedStack} → {@code destroyingItem}, {@code blockBreakingSoundCooldown} →
 * {@code destroyTicks}, {@code getBlockBreakingProgress} → {@code getDestroyStage}.
 *
 * <p>Because the injector cancels and replaces the vanilla method wholesale, the copy below
 * has to track vanilla. 26.2 also changed the creative branch from {@code gameMode.isCreative()}
 * to {@code player.getAbilities().instabuild} — mirrored here. 26.3 added {@code destroyDirection}
 * and the start-of-grind {@code addBreakingBlockEffects} call — mirrored too.
 */
@Mixin(MultiPlayerGameMode.class)
public abstract class ClientPlayerInteractionManagerMixin {

    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    private GameType localPlayerMode;

    // private in the target; declared public to match meteor-client's shadow of the same
    // method, so the two mixins agree on the visibility Mixin conforms it to.
    @Shadow
    public abstract void startPrediction(ClientLevel level, PredictiveAction predictiveAction);

    @Shadow
    public abstract boolean destroyBlock(BlockPos pos);

    @Shadow
    private int destroyDelay;

    @Shadow
    private boolean isDestroying;

    @Shadow
    protected abstract boolean sameDestroyTarget(BlockPos pos);

    @Shadow
    @Final
    private ClientPacketListener connection;

    @Shadow
    private float destroyProgress;

    @Shadow
    private BlockPos destroyBlockPos;

    @Shadow
    private Direction destroyDirection;

    @Shadow
    private ItemStack destroyingItem;

    @Shadow
    private float destroyTicks;

    @Shadow
    public abstract int getDestroyStage();

    // 26.2: attackBlock -> startDestroyBlock
    @Inject(method = "startDestroyBlock", at = @At(value = "HEAD"), cancellable = true)
    private void attackBlock(BlockPos pos, Direction direction, CallbackInfoReturnable<Boolean> cir) {
        cir.cancel();
        if (this.minecraft.player.blockActionRestricted(this.minecraft.level, pos, this.localPlayerMode)) {
            cir.setReturnValue(false);
        } else if (!this.minecraft.level.getWorldBorder().isWithinBounds(pos)) {
            cir.setReturnValue(false);
        } else {
            BlockState blockState;
            // 26.2: vanilla gates this on the abilities flag, not on the game mode
            if (this.minecraft.player.getAbilities().instabuild) {
                blockState = this.minecraft.level.getBlockState(pos);
                this.minecraft.getTutorial().onDestroyBlock(this.minecraft.level, pos, blockState, 1.0F);
                this.startPrediction(this.minecraft.level, (sequence) -> {
                    this.destroyBlock(pos);
                    return new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, pos, direction, sequence);
                });
                this.destroyDelay = 5;
            } else if (!this.isDestroying || !this.sameDestroyTarget(pos)) {
                if (this.isDestroying) {
                    this.connection.send(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.ABORT_DESTROY_BLOCK, this.destroyBlockPos, direction));
                }

                blockState = this.minecraft.level.getBlockState(pos);
                this.minecraft.getTutorial().onDestroyBlock(this.minecraft.level, pos, blockState, 0.0F);
                Set<BlockPos> extraBreaks = new HashSet<>();
                this.startPrediction(this.minecraft.level, (sequence) -> {
                    boolean bl = !blockState.isAir();
                    if (bl && this.destroyProgress == 0.0F) {
                        blockState.attack(this.minecraft.level, pos, this.minecraft.player);
                    }

                    if (bl && blockState.getDestroyProgress(this.minecraft.player,
                            this.minecraft.player.level(), pos) >= 1.0F) {
                        val betterMine = Modules.get().get(BetterMine.class);


                        if (betterMine.isActive() && betterMine.blocks.get() > 0 && ThreadLocalRandom.current().nextDouble() <= betterMine.chance.get()) {
                            this.getReachBlocks().stream().filter((blockPos) -> {
                                BlockState state = minecraft.level.getBlockState(blockPos);
                                return state.getBlock().defaultDestroyTime() > -1.0F && !state.liquid() && !state.isAir() && !blockPos.equals(pos);
                            }).limit(betterMine.blocks.get()).forEach(next -> {
                                BlockState nextBlock = this.minecraft.level.getBlockState(next);
                                float breakingDelta = nextBlock.getDestroyProgress(this.minecraft.player, this.minecraft.level, next);
                                if (breakingDelta >= 1.0F) extraBreaks.add(next);
                            });
                        }
                        this.destroyBlock(pos);
                    } else {
                        this.isDestroying = true;
                        this.destroyBlockPos = pos;
                        // 26.3: continueDestroyBlock sends CHANGE_DESTROY_DIRECTION whenever this
                        // differs from its face, so leaving it null costs one extra packet per block.
                        this.destroyDirection = direction;
                        this.destroyingItem = this.minecraft.player.getMainHandItem();
                        this.destroyProgress = 0.0F;
                        this.destroyTicks = 0.0F;
                        this.minecraft.level.destroyBlockProgress(this.minecraft.player.getId(), this.destroyBlockPos, this.getDestroyStage());
                        this.minecraft.level.addBreakingBlockEffects(this.destroyBlockPos, this.destroyDirection, true);
                    }

                    return new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, pos, direction, sequence);
                });
                sendExtraBreaks(extraBreaks);
            }

            cir.setReturnValue(true);
        }
    }

    /**
     * Breaks the blocks BetterMine picked up alongside the one under the crosshair —
     * with a start packet each and nothing else.
     *
     * <p>This used to send {@code START_DESTROY_BLOCK} (behind a setting) and then
     * {@code STOP_DESTROY_BLOCK} for every neighbour. The pair is what GrimAC reports
     * as {@code AirLiquidBreak ... block=air, type=FINISHED_DIGGING}: its
     * {@code CheckManagerListener.handleDigging} empties the position in its own world
     * copy the moment a start arrives for a block the tool one-shots
     * ({@code getBlockDamage(...) >= 1}), so the finish that followed was always aimed
     * at air by the time it landed. The neighbours here are filtered on
     * {@code breakingDelta >= 1.0F}, i.e. they are <em>exactly</em> the one-shot case,
     * so the pair flagged on every single extra block.
     *
     * <p>The start alone is enough: the server's own {@code ServerPlayerGameMode}
     * destroys a block on {@code START_DESTROY_BLOCK} when its computed progress
     * reaches 1, which is the same path the block under the crosshair takes. The
     * finish only ever told the server something it had already done.
     *
     * <p>Sent after {@code startPrediction} returns rather than from inside the
     * predictive action, so the packet order stays abort → start(crosshair) →
     * start(neighbour): Grim's {@code PositionBreakB} flags a cancel whose face is
     * not cleared by the very next start, and slipping the neighbour packets in
     * between did exactly that.
     */
    @Unique
    private void sendExtraBreaks(Set<BlockPos> extraBreaks) {
        for (BlockPos next : extraBreaks) {
            this.minecraft.getConnection().send(new ServerboundPlayerActionPacket(
                ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK, next, Direction.UP));
            this.minecraft.level.destroyBlockProgress(this.minecraft.player.getId(), next, 9);
        }
    }

    // @Unique: this helper is merged into MultiPlayerGameMode, which every client mod
    // mixes into — an unprefixed name risks colliding with someone else's helper.
    @Unique
    private Set<BlockPos> getReachBlocks() {
        val blockPos = new HashSet<BlockPos>();
        val reach = this.minecraft.player.getAttributeBaseValue(Attributes.BLOCK_INTERACTION_RANGE);
        val tickDelta = this.minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(true);
        var cameraPos = this.minecraft.getCameraEntity().getEyePosition(tickDelta);
        val rotation = minecraft.player.getViewVector(tickDelta);
        val reachPos = cameraPos.add(rotation.x * reach, rotation.y * reach, rotation.z * reach);
        val decreasedRotation = rotation.scale(0.1);
        while ((int) cameraPos.distanceTo(reachPos) != 0) {
            cameraPos = cameraPos.add(decreasedRotation);
            blockPos.add(BlockPos.containing(cameraPos));
        }
        blockPos.add(BlockPos.containing(reachPos));
        return new HashSet<>(blockPos);
    }
}
