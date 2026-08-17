package ru.smole.addon.mixin.network;

import meteordevelopment.meteorclient.MeteorClient;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.network.DisconnectionDetails;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.smole.addon.event.network.DisconnectEvent;

/**
 * Publishes the disconnect reason.
 *
 * <p>Targets {@code ClientCommonPacketListenerImpl} because that is where
 * {@code onDisconnected} is declared — {@code ClientPlayNetworkHandler} inherits it
 * without overriding, and Mixin cannot inject into an inherited method. Injecting here
 * also covers timeouts and lost connections, not just server-sent kicks.
 *
 * <p>Runs on the main client thread, not the netty thread: {@code ClientConnection}
 * only stores the {@code DisconnectionDetails} and closes the channel when
 * {@code channelInactive} fires on netty; {@code handleDisconnection()} — which
 * actually invokes {@code onDisconnected} — is called from {@code ClientConnection.tick()},
 * which is driven by {@code MinecraftClient.tick()}. A subscriber must not block here:
 * any network call (e.g. a Discord REST request) has to be dispatched to a worker thread
 * instead of run synchronously, or it will freeze the client.
 */
@Mixin(ClientCommonPacketListenerImpl.class)
public abstract class ClientCommonNetworkHandlerMixin {

    // 26.2: onDisconnected -> onDisconnect
    @Inject(method = "onDisconnect", at = @At("HEAD"))
    private void onDisconnected(DisconnectionDetails info, CallbackInfo ci) {
        String reason = info == null || info.reason() == null ? "" : info.reason().getString();
        MeteorClient.EVENT_BUS.post(new DisconnectEvent(reason));
    }
}
