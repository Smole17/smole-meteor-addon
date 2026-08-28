package ru.smole.addon.mixin.player;

import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import ru.smole.addon.feature.superminer.runtime.ServerAim;

/**
 * Sends SuperMiner's aim without turning the player.
 *
 * <p>26.2 {@code LocalPlayer.sendPosition()} reads each angle twice — once to build
 * {@code ServerboundMovePlayerPacket.Rot}/{@code PosRot}, once to store
 * {@code yRotLast}/{@code xRotLast}, which is what next tick's "has the angle moved enough
 * to be worth a packet" test compares against. Both reads go through the redirects below,
 * so the sent angle and the comparison are drawn from the same stream; redirecting only the
 * first would make the client believe it had already sent an angle it never sent.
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
                 target = "Lnet/minecraft/client/player/LocalPlayer;getYRot()F"))
    private float smoleServerYaw(LocalPlayer self) {
        return ServerAim.yaw(self.getYRot());
    }

    @Redirect(
        method = "sendPosition",
        at = @At(value = "INVOKE",
                 target = "Lnet/minecraft/client/player/LocalPlayer;getXRot()F"))
    private float smoleServerPitch(LocalPlayer self) {
        return ServerAim.pitch(self.getXRot());
    }
}
