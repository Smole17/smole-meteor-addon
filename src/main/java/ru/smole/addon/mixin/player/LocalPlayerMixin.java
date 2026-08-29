package ru.smole.addon.mixin.player;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec2;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import ru.smole.addon.feature.superminer.MoveFixPolicy;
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

    /**
     * MoveFix: walk where the aim points, not where the camera does.
     *
     * <p>26.2 derives movement from {@code modifyInput(input.getMoveVector())} inside
     * {@code applyInput}, and sends the raw key presses separately in
     * {@code ServerboundPlayerInputPacket}. Rotating the vector here — and only here —
     * leaves the keys honest while the walk follows the silent yaw, so the server's
     * reconstruction matches the positions it receives. See {@link MoveFixPolicy}.
     */
    @Inject(method = "modifyInput", at = @At("RETURN"), cancellable = true)
    private void smoleMoveFix(Vec2 input, CallbackInfoReturnable<Vec2> cir) {
        if (!ServerAim.active()) return;

        Vec2 out = cir.getReturnValue();
        if (out == null || (out.x == 0f && out.y == 0f)) return;

        LocalPlayer self = (LocalPlayer) (Object) this;
        float clientYaw = self.getYRot();
        float serverYaw = ServerAim.yaw(clientYaw);
        MoveFixPolicy.Move fixed = MoveFixPolicy.rotate(out.x, out.y, serverYaw, clientYaw);

        cir.setReturnValue(new Vec2(fixed.strafe(), fixed.forward()));
    }
}
