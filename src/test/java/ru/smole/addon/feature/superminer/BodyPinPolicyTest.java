package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the detector for the one wedge the module could never see: the body held
 * against an obstacle while the sweep happily mines everything else around it.
 *
 * <p>Both existing watchdogs are cleared by {@code onBlockBroke()}, so a miner
 * breaking 13-18 blocks a second can be pinned indefinitely and neither ever
 * counts past 1. The movement watchdog also measures the eye in 3-D, so a layer
 * descent (pure Y motion) reads as "forward progress" on top of that. Observed
 * 2026-08-03: {@code state M20 W0 I0}, {@code fwd 100%}, {@code stuck 0/0} and a
 * healthy BPS, for as long as the user watched — the body never advanced a block.
 *
 * <p>Hence a detector that is deliberately NOT break-gated and deliberately
 * horizontal-only: the only question it asks is "we are pushing forward — has the
 * body actually gone anywhere?".
 */
class BodyPinPolicyTest {

    /** 1.5s window, 0.5-block progress bound — the values the miner runs. */
    private static BodyPinPolicy policy() {
        return new BodyPinPolicy(30, 0.25);
    }

    @Test
    @DisplayName("a body that never moves fires exactly once per window")
    void pinnedBodyFires() {
        BodyPinPolicy pin = policy();
        for (int i = 0; i < 29; i++) {
            assertFalse(pin.advance(true, 10.0, 10.0), "fired early at tick " + i);
        }
        assertTrue(pin.advance(true, 10.0, 10.0));
        // ...and re-arms rather than latching on: the next fire is a whole window away.
        for (int i = 0; i < 29; i++) assertFalse(pin.advance(true, 10.0, 10.0));
        assertTrue(pin.advance(true, 10.0, 10.0));
    }

    @Test
    @DisplayName("a body that advances never fires")
    void movingBodyNeverFires() {
        BodyPinPolicy pin = policy();
        double x = 10.0;
        for (int i = 0; i < 200; i++) {
            x += 0.2; // ordinary creep pace
            assertFalse(pin.advance(true, x, 10.0), "fired while advancing at tick " + i);
        }
    }

    @Test
    @DisplayName("sub-threshold jitter against a wall still counts as pinned")
    void jitterIsStillPinned() {
        BodyPinPolicy pin = policy();
        boolean fired = false;
        for (int i = 0; i < 60; i++) {
            // +-0.2 of wobble: the body is visibly pressed against the face, not walking.
            fired |= pin.advance(true, 10.0 + (i % 2 == 0 ? 0.2 : -0.2), 10.0);
        }
        assertTrue(fired);
    }

    @Test
    @DisplayName("progress re-anchors the window, so the clock restarts from there")
    void progressReAnchors() {
        BodyPinPolicy pin = policy();
        for (int i = 0; i < 29; i++) pin.advance(true, 10.0, 10.0);
        // One block of real progress on the 30th tick: this is not a pin.
        assertFalse(pin.advance(true, 11.0, 10.0));
        // ...and the clock starts again from the new anchor.
        for (int i = 0; i < 29; i++) assertFalse(pin.advance(true, 11.0, 10.0));
        assertTrue(pin.advance(true, 11.0, 10.0));
    }

    @Test
    @DisplayName("progress is measured on both horizontal axes")
    void progressOnZAlsoCounts() {
        BodyPinPolicy pin = policy();
        for (int i = 0; i < 29; i++) pin.advance(true, 10.0, 10.0);
        assertFalse(pin.advance(true, 10.0, 11.0));
    }

    @Test
    @DisplayName("not pressing forward is not a pin, however long the body stands still")
    void idleBodyIsNotPinned() {
        BodyPinPolicy pin = policy();
        for (int i = 0; i < 200; i++) {
            assertFalse(pin.advance(false, 10.0, 10.0), "fired while not creeping at tick " + i);
        }
    }

    @Test
    @DisplayName("a gap in the creep restarts the window: only sustained pushing counts")
    void creepGapRestartsWindow() {
        BodyPinPolicy pin = policy();
        for (int i = 0; i < 29; i++) pin.advance(true, 10.0, 10.0);
        pin.advance(false, 10.0, 10.0);          // one tick of not creeping
        assertFalse(pin.advance(true, 10.0, 10.0)); // ...so the 30th push is a fresh tick 1
        for (int i = 0; i < 28; i++) assertFalse(pin.advance(true, 10.0, 10.0));
        assertTrue(pin.advance(true, 10.0, 10.0));
    }

    @Test
    @DisplayName("reset clears the window without firing")
    void resetClearsWindow() {
        BodyPinPolicy pin = policy();
        for (int i = 0; i < 29; i++) pin.advance(true, 10.0, 10.0);
        pin.reset();
        assertFalse(pin.advance(true, 10.0, 10.0));
    }

    @Test
    @DisplayName("descending in place is not horizontal progress")
    void verticalMotionIsNotProgress() {
        BodyPinPolicy pin = policy();
        // The layer descent moves the body a block down every few ticks; the pin
        // must not read that as getting past the obstacle in front (the exact hole
        // the 3-D stall anchor has).
        boolean fired = false;
        for (int i = 0; i < 30; i++) fired |= pin.advance(true, 10.0, 10.0);
        assertTrue(fired);
    }
}
