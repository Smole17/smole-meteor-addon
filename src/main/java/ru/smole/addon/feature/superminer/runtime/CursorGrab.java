package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.client.Minecraft;

/**
 * Takes the client's mouse grab back when vanilla has refused to.
 *
 * <p>Why this exists at all, and why it is not a tell, is
 * {@link ru.smole.addon.feature.superminer.CursorGrabPolicy}. This is only the
 * mechanism: {@code Mouse.lockCursor()} opens with {@code if
 * (!client.isWindowFocused()) return;}, so on an unattended client — the only kind
 * that stays ungrabbed, because a focused operator's next click fixes it — calling
 * it plainly does nothing at all. {@link ru.smole.addon.mixin.input.MouseMixin}
 * redirects that one focus test and consults {@link #forcing()}, so the guard is
 * lifted for our own call and for nobody else's.
 *
 * <p><b>Vanilla's whole sequence is run, not a hand-rolled subset.</b> The tempting
 * shortcut — an accessor that writes {@code cursorLocked = true} — buys a client that
 * mines again and hands the operator back a broken window: the OS cursor is still free
 * and visible while {@code Mouse.onCursorPos} feeds its deltas into the camera, so the
 * moment they alt-tab back their mouse spins the head and wanders out of the window.
 * The real {@code lockCursor()} issues the {@code GLFW_CURSOR_DISABLED} that makes the
 * grab true, and its other two side effects are already accounted for:
 * {@code setScreen(null)} is a no-op with no screen open (and the caller guarantees
 * that), and {@code attackCooldown = 10000} is exactly the latch
 * {@link ru.smole.addon.feature.superminer.AttackLatchPolicy} exists to spend one
 * released tick clearing — which is why {@code SuperMiner} calls this BEFORE
 * {@code BreakDriver.sampleLatch()}, so the same tick already lets the key up.
 *
 * <p>Client thread only, like everything that touches {@code Mouse}.
 */
public final class CursorGrab {

    private CursorGrab() {}

    /** True only for the duration of a {@link #force} call. See the class doc. */
    private static boolean forcing;

    /** Read from {@link ru.smole.addon.mixin.input.MouseMixin}. */
    public static boolean forcing() {
        return forcing;
    }

    /**
     * Force the grab back. Callers must have established that no screen is open —
     * {@code lockCursor()} closes whatever is.
     *
     * <p>Re-entrant by construction: {@code lockCursor()} ends in {@code setScreen(null)},
     * which calls {@code lockCursor()} again, but {@code cursorLocked} is already true by
     * then and the nested call returns on its own second line.
     *
     * @return whether the grab took — {@code false} means the mixin did not apply, and a
     *         {@code grab} count climbing with nothing else changing is how that reads
     */
    public static boolean force(Minecraft mc) {
        if (mc == null || mc.mouseHandler == null) return false;
        forcing = true;
        try {
            mc.mouseHandler.grabMouse();
        } finally {
            forcing = false;
        }
        return mc.mouseHandler.isMouseGrabbed();
    }
}
