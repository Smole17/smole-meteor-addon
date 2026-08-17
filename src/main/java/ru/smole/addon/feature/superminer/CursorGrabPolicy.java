package ru.smole.addon.feature.superminer;

/**
 * Guard against vanilla's ungrabbed cursor — the tenth cause of "the head sweeps
 * a live face and nothing breaks", and the only one that never heals itself.
 *
 * <p>Read from 1.21.11 bytecode, {@code MinecraftClient} and {@code Mouse}:
 *
 * <pre>
 * handleInputEvents():
 *     handleBlockBreaking(currentScreen == null &amp;&amp; !bl
 *                         &amp;&amp; attackKey.isPressed()
 *                         &amp;&amp; mouse.isCursorLocked());
 *
 * setScreen(screen):
 *     if (screen != null) { mouse.unlockCursor(); KeyBinding.unpressAll(); ... }
 *     else                { soundManager.resumeAll(); mouse.lockCursor(); }
 *
 * Mouse.lockCursor():
 *     if (!client.isWindowFocused()) return;      // &lt;-- cursorLocked stays FALSE
 *     if (cursorLocked) return;
 *     ...
 *     cursorLocked = true;
 *     InputUtil.setCursorParameters(window, GLFW_CURSOR_DISABLED, x, y);
 *     client.setScreen(null);
 *     client.attackCooldown = 10000;
 *
 * MinecraftClient.onWindowFocusChanged(focused):
 *     this.windowFocused = focused;               // and nothing else
 * </pre>
 *
 * <p>So <em>every</em> screen that opens ungrabs the cursor unconditionally, and the
 * close that should grab it back is refused outright whenever the game window is not
 * focused. Regaining focus does not retry — {@code onWindowFocusChanged} writes one
 * field. The single remaining re-lock path in the whole client is
 * {@code Mouse.onMouseButton}, i.e. a <em>physical</em> mouse click on an unfocused
 * window's game view. A bot driving {@code KeyBinding.setPressed} never produces one,
 * so the state is permanent.
 *
 * <p>That {@code unlockCursor} call is not merely <em>a</em> writer of
 * {@code cursorLocked = false}, it is the <em>only</em> one in the client: across every
 * class in the 1.21.11 jar, exactly two even name the method — {@code Mouse}, which
 * declares it, and {@code MinecraftClient}, which calls it once, inside {@code setScreen}.
 * So the state this class detects is not just a symptom of a screen having opened; it is
 * proof of it.
 *
 * <p>The result is the worst shape a miner failure can take, because every other
 * subsystem keeps working: rotation is driven from our own frame handler, walking is
 * driven from {@code KeyBinding}s, the failsafe layer reacts, the alerts still send —
 * only {@code handleBlockBreaking} silently refuses, forever. On the 2026-08-06 session
 * that read as {@code stuck 5 min, break gate: cur 3428 wl 2}: the miner sat aimed at
 * wanted blocks holding the attack key for the whole window, and vanilla broke nothing.
 *
 * <p><b>Do not assume the screen was the death screen.</b> On that session it was not: the
 * respawn was immediate and into another world, and {@code setScreen(null)} while dead has
 * a branch that calls {@code player.requestRespawn()} and leaves the screen null, which
 * never ungrabs at all. Nor does a plain dimension change — 1.21.11 has no
 * {@code DownloadingTerrainScreen} left to open. What does open on a world move is
 * {@code ReconfiguringScreen}, via {@code onEnterReconfiguration ->
 * enterReconfiguration -> setScreenAndRender}, which is how a server hands a player to
 * another world or backend; a server-sent container menu and our own inventory capture
 * ({@code GameScreenshotSource}, off by default) do it on exactly the same terms. The
 * break-gate census cannot tell them apart — the module stands down while a screen is up,
 * so the open and close never reach it — which is why the recovery logs the last screen's
 * class name rather than leaving the next investigation to reason it out.
 *
 * <p><b>Why regrabbing is not a tell.</b> Unlike {@code attackCooldown}, this is not a
 * write to a state the client cannot reach: {@code cursorLocked == true} with the window
 * unfocused is precisely what every player who alt-tabs out of a running game is left in
 * — {@code unlockCursor} is never called on focus loss. We are restoring the state the
 * close was already trying to restore, and the grab is client-local: not one packet
 * changes. See {@code ru.smole.addon.mixin.input.MouseMixin} for how the focus guard is
 * lifted for our own call and nobody else's.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes; the probes that produce its
 * inputs stay in {@code SuperMiner}.
 */
public final class CursorGrabPolicy {

    private CursorGrabPolicy() {}

    /**
     * Whether the client's mouse grab has to be taken back this tick.
     *
     * <p>The screen term is a refusal, not a precondition we happen not to meet: a screen
     * is <em>supposed</em> to hold the cursor, {@code lockCursor()} closes whatever screen
     * is open as its last act, and the two ticks {@code GameScreenshotSource} needs to let
     * an inventory draw are ticks this must not fight.
     *
     * @param screenOpen   {@code currentScreen != null || getOverlay() != null} — the same
     *                     window {@link AttackLatchPolicy} calls "vanilla is not mining now"
     * @param cursorLocked {@code mc.mouseHandler.isCursorLocked()}
     * @return {@code true} when the grab must be forced back
     */
    public static boolean mustRegrab(boolean screenOpen, boolean cursorLocked) {
        return !screenOpen && !cursorLocked;
    }
}
