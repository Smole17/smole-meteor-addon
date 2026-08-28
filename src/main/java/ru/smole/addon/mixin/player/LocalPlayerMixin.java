package ru.smole.addon.mixin.player;

import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import ru.smole.addon.feature.superminer.runtime.ServerAim;

/**
 * Sends SuperMiner's aim without turning the player.
 *
 * <p>26.2 {@code LocalPlayer.sendPosition()} reads each angle at four sites: (1) in the delta
 * calculation that decides whether the rotation changed enough to be worth a packet, (2) in the
 * {@code PosRot} branch to build a combined packet, (3) in the mutually-exclusive {@code Rot}
 * branch to build a rotation-only packet, and (4) to store {@code yRotLast}/{@code xRotLast}
 * for next tick's delta check. All four redirects below ensure that the decision read (1) and
 * the packet reads (2, 3) all draw from the same published stream; the {@code *Last} store (4)
 * then reflects what was actually sent. Narrowing the redirect would break Silent mode by leaving
 * the decision read on the frozen player rotation.
 *
 * <p><b>Why not {@code @Overwrite}.</b> Meteor injects at HEAD and TAIL of this exact
 * method to post {@code SendMovementPacketsEvent.Pre}/{@code Post}, which carry its own
 * {@code Rotations}, NoFall and more; an overwrite clobbers them. A redirect also leaves no
 * copy of a vanilla body to keep in sync on the next update.
 *
 * <p><b>Scope.</b> With {@link ServerAim} inactive both methods return the argument they
 * were handed, which is the value vanilla was about to use — so with the miner off, or in
 * {@code Client} mode, this mixin is the identity.
 */
@Mixin(LocalPlayer.class)
public abstract class LocalPlayerMixin {

    @Redirect(
        method = "sendPosition",
        at = @At(value = "INVOKE",
                 target = "Lnet/minecraft/client/player/LocalPlayer;getYRot()F"),
        expect = 4) // warn if a 26.x refactor changes the number of call sites
    private float smoleServerYaw(LocalPlayer self) {
        return ServerAim.yaw(self.getYRot());
    }

    @Redirect(
        method = "sendPosition",
        at = @At(value = "INVOKE",
                 target = "Lnet/minecraft/client/player/LocalPlayer;getXRot()F"),
        expect = 4) // warn if a 26.x refactor changes the number of call sites
    private float smoleServerPitch(LocalPlayer self) {
        return ServerAim.pitch(self.getXRot());
    }
}
