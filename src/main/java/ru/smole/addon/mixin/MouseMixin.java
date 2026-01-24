package ru.smole.addon.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Mouse;
import ru.smole.addon.feature.SuperMiner;

/**
 * Mixin to restore client rotation after Meteor's Rotations.rotate() changes it.
 * This allows client camera to move freely while server rotation is controlled by SuperMiner.
 */
@Mixin(Mouse.class)
public class MouseMixin {

    @Inject(method = "updateMouse", at = @At("HEAD"))
    private void onUpdateMouseHead(CallbackInfo ci) {
        // Save client rotation before mouse update (in case Rotations.rotate changed it)
        SuperMiner.saveClientRotation();
    }

    @Inject(method = "updateMouse", at = @At("TAIL"))
    private void onUpdateMouseTail(CallbackInfo ci) {
        // After mouse movement applied, nothing to do here
        // The restoration happens in SuperMiner's tick after Rotations.rotate()
    }
}
