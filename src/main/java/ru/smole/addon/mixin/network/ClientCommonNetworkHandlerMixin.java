package ru.smole.addon.mixin.network;

import meteordevelopment.meteorclient.MeteorClient;
import net.minecraft.client.network.ClientCommonNetworkHandler;
import net.minecraft.network.DisconnectionInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.smole.addon.event.network.DisconnectEvent;

/**
 * Publishes the disconnect reason.
 *
 * <p>Targets {@code ClientCommonNetworkHandler} because that is where
 * {@code onDisconnected} is declared — {@code ClientPlayNetworkHandler} inherits it
 * without overriding, and Mixin cannot inject into an inherited method. Injecting here
 * also covers timeouts and lost connections, not just server-sent kicks.
 *
 * <p>Netty thread. Posts and returns; whoever listens is responsible for not touching
 * the world from here.
 */
@Mixin(ClientCommonNetworkHandler.class)
public abstract class ClientCommonNetworkHandlerMixin {

    @Inject(method = "onDisconnected", at = @At("HEAD"))
    private void onDisconnected(DisconnectionInfo info, CallbackInfo ci) {
        String reason = info == null || info.reason() == null ? "" : info.reason().getString();
        MeteorClient.EVENT_BUS.post(new DisconnectEvent(reason));
    }
}
