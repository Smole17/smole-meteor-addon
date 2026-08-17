package ru.smole.addon.mixin.input;

import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import ru.smole.addon.feature.superminer.runtime.CursorGrab;

/**
 * Lets SuperMiner take the mouse grab back on a window that is not focused.
 *
 * <p>1.21.11 {@code MouseHandler.lockCursor()} opens with a hard return:
 *
 * <pre>
 * public void lockCursor() {
 *     if (!this.client.isWindowFocused()) return;   // &lt;-- redirected below
 *     if (this.cursorLocked) return;
 *     ...
 * }
 * </pre>
 *
 * <p>Which means every screen that closes while the window sits in the background leaves
 * the client permanently ungrabbed, and vanilla's only remaining way back is a physical
 * mouse click. {@code handleBlockBreaking} takes {@code mouse.isCursorLocked()} as a term,
 * so an unattended miner that dies — the death screen ungrabs, the respawn's
 * {@code setScreen(null)} is refused this grab — sweeps a live face breaking nothing for
 * the rest of the session. See {@code CursorGrabPolicy} for the full chain.
 *
 * <p><b>Scope.</b> The redirect changes nothing for anyone but us: it only ever widens
 * the test while {@link CursorGrab#forcing()} is true, which is true only inside
 * {@link CursorGrab#force}. Every other caller — {@code setScreen(null)},
 * {@code MouseHandler.onMouseButton} — sees the vanilla answer.
 *
 * <p>Meteor's own {@code MouseMixin} injects into {@code onMouseButton} and
 * {@code onMouseScroll} only, so there is no overlap with this redirect.
 */
@Mixin(MouseHandler.class)
public abstract class MouseMixin {

    @Redirect(
        // 26.2: lockCursor -> grabMouse, isWindowFocused -> isWindowActive
        method = "grabMouse",
        at = @At(value = "INVOKE",
                 target = "Lnet/minecraft/client/Minecraft;isWindowActive()Z"))
    private boolean smoleAllowBackgroundGrab(Minecraft client) {
        return client.isWindowActive() || CursorGrab.forcing();
    }
}
