package ru.smole.addon.mixin;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.prediction.BlockStatePredictionHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(ClientLevel.class)
public interface IClientLevelAccessor {

    /**
     * The handler vanilla opens around every predicted block change. Package-private
     * in the target, and {@code ru.smole.addon.protocol.DigPacketFilter} needs it:
     * {@code isPredicting()} is the one bit that separates a digging packet written
     * by vanilla's own break flow — which has legitimately emptied the position
     * client-side inside {@code MultiPlayerGameMode.startPrediction} before the
     * packet leaves — from a module writing a raw packet at a position nothing
     * touched.
     */
    @Invoker("getBlockStatePredictionHandler")
    BlockStatePredictionHandler invokeGetBlockStatePredictionHandler();
}
