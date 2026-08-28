package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the rule that decides when a head-turn is free.
 *
 * <p>Every number here is taken off the 2026-08-04 side-by-side log: the bot averaged
 * 16.8 BPS against the human's 18.3, and the whole 1.5 BPS was 34 ticks in which the
 * crosshair rested on WorldGuard-protected mass — runs of 9 and 14 consecutive ticks,
 * far too long to be a transit between two blocks. See {@link DeadAimPolicy}.
 */
class DeadAimPolicyTest {

    /** A gated run flown by a MOVING head — the transit the threshold exists to protect. */
    private static DeadAimPolicy runOf(int deadTicks) {
        DeadAimPolicy p = new DeadAimPolicy();
        for (int i = 0; i < deadTicks; i++) p.tick(true, false);
        return p;
    }

    /** The same run with the head motionless — a park, which no transit can be. */
    private static DeadAimPolicy parkOf(int deadTicks) {
        DeadAimPolicy p = new DeadAimPolicy();
        for (int i = 0; i < deadTicks; i++) p.tick(true, true);
        return p;
    }

    @Test
    @DisplayName("a single dead tick is a graze, not a stall")
    void oneDeadTickIsNotDead() {
        // The crosshair crossing one protected block mid-glide is normal and costs one
        // tick. Reacting to it would re-pick the pass on every graze and stutter the
        // head — the same mistake the creep made when it stopped the BODY for a graze.
        assertFalse(runOf(1).dead());
        assertFalse(runOf(DeadAimPolicy.DEAD_RUN_TICKS - 1).dead());
    }

    @Test
    @DisplayName("a normal transit between two blocks is not a stall")
    void aTransitIsNotDead() {
        // The threshold's whole job is to sit ABOVE a transit, and it was not doing it.
        // Head travel per broken block is measured at 6.4 ticks (the census quoted in the
        // 2026-08-21 watchdog commit), and a transit is gated end to end: the crosshair is
        // off the committed target the entire time it is flying to it, and on the user's
        // 2026-08-22 mine it crosses whitelist-refused sand and gravel on the way. At 3 the
        // rule fired halfway through every ordinary glide and threw the aim commit away,
        // which re-picked the pass, which lengthened the next glide.
        //
        // Measured over 489 mining windows of that session: windows whose longest gated run
        // reached 6+ ticks ran 0.98 BPS against 1.61 for windows that stayed under 3, with
        // twice the abandoned progress (0.22 vs 0.12 blocks a window) and twice the head
        // travel per block (95 vs 47 degrees).
        assertFalse(runOf(6).dead(), "6 ticks is the measured length of an ordinary transit");
        assertFalse(runOf(7).dead());
    }

    @Test
    @DisplayName("a run at the threshold is a stall and frees the turn")
    void sustainedRunIsDead() {
        assertTrue(runOf(DeadAimPolicy.DEAD_RUN_TICKS).dead());
        // The runs this class was written for, off the 2026-08-04 log quoted above.
        assertTrue(runOf(9).dead());
        assertTrue(runOf(14).dead());
    }

    @Test
    @DisplayName("one productive tick re-arms the pass")
    void productiveTickResets() {
        DeadAimPolicy p = runOf(14);
        assertTrue(p.dead());
        p.tick(false, false);
        assertFalse(p.dead(), "a break resolves the stall; the veto must be live again");
        assertEquals(0, p.run());
    }

    @Test
    @DisplayName("the run counts consecutive ticks only")
    void runIsConsecutive() {
        DeadAimPolicy p = new DeadAimPolicy();
        p.tick(true, false);
        p.tick(true, false);
        p.tick(false, false);
        p.tick(true, false);
        assertEquals(1, p.run());
        assertFalse(p.dead());
    }

    // --- the still-head rule, measured 2026-08-07 -------------------------------------

    @Test
    @DisplayName("a motionless head breaking nothing is dead below the transit threshold")
    void stillRunIsDeadEarly() {
        // 484 windows: BPS runs 15.66 / 13.36 / 10.75 / 8.48 as `hd still` climbs through
        // 0-1 / 1-3 / 3-6 / 6+ ticks a second, and `off` FALLS across that gradient
        // (24.7 -> 12.4 degrees). The head has arrived and stopped; it is not chasing an
        // aim it cannot fly. The transit threshold never saw those: 330 of 484 windows
        // peaked at a run of 2 or less, so DEAD_RUN_TICKS did not fire once in them,
        // while they still bled 3.45 gated ticks a second.
        assertTrue(DeadAimPolicy.STILL_RUN_TICKS < DeadAimPolicy.DEAD_RUN_TICKS,
            "a park must be caught sooner than a transit, or the rule adds nothing");
        assertTrue(parkOf(DeadAimPolicy.STILL_RUN_TICKS).dead());
        assertFalse(runOf(DeadAimPolicy.STILL_RUN_TICKS).dead(),
            "the same run flown by a moving head is a transit and must still be protected");
    }

    @Test
    @DisplayName("one still tick is an ease turning around, not a park")
    void oneStillTickIsNotDead() {
        // The glide decelerates through zero at a pass endpoint, so a single motionless
        // tick is an artifact of the ease. Two consecutive — a tenth of a second of a head
        // that has neither moved nor broken anything — cannot be.
        assertFalse(parkOf(1).dead());
    }

    @Test
    @DisplayName("head movement re-arms the transit protection mid-run")
    void movementResetsTheStillRun() {
        // The whole guarantee: however long a glide crosses dead mass, it is never cut
        // short by THIS rule. Only DEAD_RUN_TICKS may end it.
        DeadAimPolicy p = new DeadAimPolicy();
        p.tick(true, true);
        p.tick(true, false);
        assertFalse(p.dead(), "the head moved; the still run is broken and 2 gated ticks is a transit");
        assertEquals(2, p.run(), "the gated run itself is untouched by head movement");
    }

    @Test
    @DisplayName("a still park is censused separately from the gated total")
    void stillTicksAreCensused() {
        // Diagnostics must self-deliver: the next session's log has to say whether this
        // rule fired at all, or the measurement that justified it cannot be repeated.
        DeadAimPolicy p = new DeadAimPolicy();
        p.tick(true, true);
        p.tick(true, false);
        p.tick(true, true);
        assertEquals(3, p.windowTicks());
        assertEquals(2, p.windowStillTicks());
    }

    @Test
    @DisplayName("a productive tick ends a still park too")
    void productiveTickResetsTheStillRun() {
        DeadAimPolicy p = parkOf(6);
        assertTrue(p.dead());
        p.tick(false, true);
        assertFalse(p.dead(), "a break resolves the park even if the head is still resting");
    }

    @Test
    @DisplayName("the window census keeps the longest run, not the last")
    void censusKeepsLongestRun() {
        // The diag line prints one number per second; a 14-tick stall followed by a
        // 1-tick graze must not read as a 1-tick window.
        DeadAimPolicy p = new DeadAimPolicy();
        for (int i = 0; i < 9; i++) p.tick(true, false);
        p.tick(false, false);
        p.tick(true, false);
        assertEquals(10, p.windowTicks());
        assertEquals(9, p.windowLongestRun());
    }

    @Test
    @DisplayName("clearing the window keeps the live run")
    void clearWindowKeepsLiveRun() {
        // The diag window ends on an arbitrary tick — mid-stall as often as not. Zeroing
        // the live run there would hand the veto back to a head that is still parked on
        // dead mass, once a second, forever.
        // Stated against the threshold, not a literal: this test is about clearWindow, and
        // it read as a threshold test only because it happened to pick a number that was a
        // stall when DEAD_RUN_TICKS was 3.
        DeadAimPolicy p = runOf(DeadAimPolicy.DEAD_RUN_TICKS);
        p.clearWindow();
        assertEquals(0, p.windowTicks());
        assertTrue(p.dead(), "the stall did not end just because the log line printed");
        assertEquals(DeadAimPolicy.DEAD_RUN_TICKS, p.run());
    }
}
