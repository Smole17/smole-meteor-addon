package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the mouse-grab recovery. Every case here mirrors a branch read out of
 * 1.21.11 {@code Mouse}/{@code MinecraftClient} bytecode — see
 * {@link CursorGrabPolicy} for the citations.
 */
class CursorGrabPolicyTest {

    @Test
    @DisplayName("no screen and an ungrabbed cursor is the dead state — regrab")
    void ungrabbedWithNoScreenRegrabs() {
        // The 2026-08-06 session, exactly: `cur 3428 wl 2`. Our own gates all ran (which
        // means no screen was open — the module stands down otherwise), and vanilla's
        // cursor term was the only thing false. A client cannot reach this state on its
        // own and then leave it: the sole re-lock path is a physical mouse click.
        assertTrue(CursorGrabPolicy.mustRegrab(false, false));
    }

    @Test
    @DisplayName("a grabbed cursor is the healthy state — never touch it")
    void grabbedCursorIsLeftAlone() {
        assertFalse(CursorGrabPolicy.mustRegrab(false, true));
    }

    @Test
    @DisplayName("an open screen owns the cursor — the operator's, or ours")
    void openScreenIsNeverFoughtOver() {
        // A screen is SUPPOSED to ungrab the cursor, and lockCursor() closes whatever
        // screen is open as its last act (`setScreen(null)` at offset 93). Regrabbing
        // here would rip the operator's inventory shut from under them, and would fight
        // GameScreenshotSource for the two settle ticks its capture needs.
        assertFalse(CursorGrabPolicy.mustRegrab(true, false));
        assertFalse(CursorGrabPolicy.mustRegrab(true, true));
    }
}
