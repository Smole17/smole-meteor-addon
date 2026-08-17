package ru.smole.addon.mixin.hud;

import meteordevelopment.meteorclient.MeteorClient;
import net.minecraft.client.gui.Hud;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.smole.addon.event.chat.NewOverlayMessageEvent;
import ru.smole.addon.event.chat.SubtitleMessageEvent;

// 26.2: HUD выделен из Gui в отдельный Hud
@Mixin(Hud.class)
public class InGameHudMixin {
    
    @Inject(method = "setOverlayMessage", at = @At("HEAD"))
    private void setOverlayMessage(Component message, boolean tinted, CallbackInfo ci) {
        if (message == null) return;
        
       MeteorClient.EVENT_BUS.post(new NewOverlayMessageEvent(message));
    }

    @Inject(method = "setSubtitle", at = @At("HEAD"))
    private void setTitle(Component title, CallbackInfo ci) {
        if (title == null) return;

       MeteorClient.EVENT_BUS.post(new SubtitleMessageEvent(title));
    }
}
