package ru.smole.addon.mixin.hud;

import meteordevelopment.meteorclient.MeteorClient;
import net.minecraft.client.gui.hud.InGameHud;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ru.smole.addon.event.chat.NewOverlayMessageEvent;
import ru.smole.addon.event.chat.SubtitleMessageEvent;

@Mixin(InGameHud.class)
public class InGameHudMixin {
    
    @Inject(method = "setOverlayMessage", at = @At("HEAD"))
    private void setOverlayMessage(Text message, boolean tinted, CallbackInfo ci) {
        if (message == null) return;
        
       MeteorClient.EVENT_BUS.post(new NewOverlayMessageEvent(message));
    }

    @Inject(method = "setSubtitle", at = @At("HEAD"))
    private void setTitle(Text title, CallbackInfo ci) {
        if (title == null) return;

       MeteorClient.EVENT_BUS.post(new SubtitleMessageEvent(title));
    }
}
