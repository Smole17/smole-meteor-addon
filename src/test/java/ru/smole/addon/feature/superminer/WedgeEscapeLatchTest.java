package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the escape hatch that the 2026-08-03 freeze proved was a no-op, and the
 * exit condition the 2026-08-04 freeze proved it was missing.
 *
 * <p>The wedge watchdog did fire — roughly once a second, exactly as designed —
 * and its readout is in the log: {@code wlk mine 1} on windows whose state census
 * is {@code W0}, i.e. the machine entered WALKING and handed straight back to
 * MINING inside the same tick, so {@code diagTick} never sampled the excursion
 * and {@code flips} stayed 0. It handed back because the watchdog's only
 * corrective act, {@code excludeWalkCluster}, writes to the walk-target exclusion
 * list, which neither {@code hasMineableCandidate()} nor {@code mineBeatsWalk()}
 * consults — so the very next line of {@code tickWalking} re-decided "there is
 * mass here, mine it", and {@code enterState(MINING)} zeroed the watchdog's own
 * counters on the way in. A rescue that the rescued state can veto is not a
 * rescue; the latch makes the walk actually happen.
 *
 * <p>The window then had no way to END on success, which is the second half and
 * the reported one-second stutter. Its only early exits were a real break — which
 * a barred miner cannot produce — and {@link TurnVetoFuse}, which disarms itself
 * the instant the body moves a block. So an escape whose walk WORKED ran the full
 * twenty ticks at zero throughput, while one that moved nothing was cut at six:
 * the log shows every {@code off} window mining at 11-20 BPS and every window
 * without one sitting at {@code W14}-{@code W20} and 0.0 BPS. Relocation is the
 * escape's success condition, so it ends the window here.
 */
class WedgeEscapeLatchTest {

    @Test
    @DisplayName("idle latch never blocks mining")
    void idleLatchAllowsMining() {
        WedgeEscapeLatch latch = new WedgeEscapeLatch();
        assertFalse(latch.active());
        assertTrue(latch.mayResumeMining());
    }

    @Test
    @DisplayName("armed latch forbids handing straight back to MINING")
    void armedLatchBlocksMining() {
        WedgeEscapeLatch latch = new WedgeEscapeLatch();
        latch.arm(3, 0, 0);
        assertTrue(latch.active());
        assertFalse(latch.mayResumeMining());
    }

    @Test
    @DisplayName("the latch expires on its own after the armed window")
    void latchExpires() {
        WedgeEscapeLatch latch = new WedgeEscapeLatch();
        latch.arm(3, 0, 0);
        latch.tick(0, 0);
        assertFalse(latch.mayResumeMining());
        latch.tick(0, 0);
        assertFalse(latch.mayResumeMining());
        latch.tick(0, 0);
        // Third tick consumes the last of the window: mining is allowed again.
        assertTrue(latch.mayResumeMining());
        assertFalse(latch.active());
    }

    @Test
    @DisplayName("ticking an idle latch never goes negative")
    void tickingIdleLatchIsSafe() {
        WedgeEscapeLatch latch = new WedgeEscapeLatch();
        latch.tick(0, 0);
        latch.tick(0, 0);
        assertTrue(latch.mayResumeMining());
        // A later arm must still take effect — an underflowed counter would not.
        latch.arm(2, 0, 0);
        assertFalse(latch.mayResumeMining());
    }

    @Test
    @DisplayName("re-arming while active restarts the full window")
    void reArmRestartsWindow() {
        WedgeEscapeLatch latch = new WedgeEscapeLatch();
        latch.arm(2, 0, 0);
        latch.tick(0, 0);
        latch.arm(4, 0, 0);
        for (int i = 0; i < 3; i++) {
            latch.tick(0, 0);
            assertFalse(latch.mayResumeMining());
        }
        latch.tick(0, 0);
        assertTrue(latch.mayResumeMining());
    }

    @Test
    @DisplayName("a real break clears the latch: progress means the wedge is gone")
    void breakClearsLatch() {
        WedgeEscapeLatch latch = new WedgeEscapeLatch();
        latch.arm(20, 0, 0);
        latch.clear();
        assertTrue(latch.mayResumeMining());
        assertFalse(latch.active());
    }

    @Test
    @DisplayName("arming with a non-positive window is a no-op, not a permanent latch")
    void armWithNonPositiveWindowIsNoOp() {
        WedgeEscapeLatch latch = new WedgeEscapeLatch();
        latch.arm(0, 0, 0);
        assertTrue(latch.mayResumeMining());
        latch.arm(-5, 0, 0);
        assertTrue(latch.mayResumeMining());
    }

    @Test
    @DisplayName("an escape that relocates the body ends there, not at the timer")
    void relocationEndsTheEscape() {
        // The reported one-second stutter. The walk did its job on tick three; barring
        // MINING for the remaining seventeen buys nothing and costs a whole second of
        // throughput, which is precisely what the field log shows: W20 at 0.0 BPS with
        // ~34 candidates in range and mine-vs-walk saying "mine here" on every tick.
        WedgeEscapeLatch latch = new WedgeEscapeLatch();
        latch.arm(20, 0, 0);

        latch.tick(0.3, 0);
        assertFalse(latch.mayResumeMining(), "still at the anchor: the escape has not worked yet");

        latch.tick(1.2, 0);
        assertTrue(latch.mayResumeMining(), "the body got somewhere: the wedge is behind us");
        assertFalse(latch.active());
    }

    @Test
    @DisplayName("sub-block drift is not a relocation")
    void driftDoesNotEndTheEscape() {
        // A stand spot half a block away is the same stand spot, and a body wobbling
        // against the wall it is wedged on has not escaped anything. Counting that as
        // success would make the latch a no-op again — the 2026-08-03 bug, restored.
        WedgeEscapeLatch latch = new WedgeEscapeLatch();
        latch.arm(20, 0, 0);

        for (int i = 0; i < 10; i++) {
            latch.tick(0.4, 0.4);   // 0.57 blocks
            assertFalse(latch.mayResumeMining());
        }
    }

    @Test
    @DisplayName("relocation is measured from the arming spot, not tick to tick")
    void relocationIsMeasuredFromTheAnchor() {
        // Ten ticks of a tenth of a block each is a body walking away, and tick-to-tick
        // displacement would score every one of them as standing still.
        WedgeEscapeLatch latch = new WedgeEscapeLatch();
        latch.arm(20, 0, 0);

        for (int i = 1; i <= 9; i++) {
            latch.tick(i * 0.1, 0);
            assertFalse(latch.mayResumeMining(), "0." + i + " blocks is still short of the bar");
        }
        latch.tick(1.0, 0);
        assertTrue(latch.mayResumeMining());
    }

    @Test
    @DisplayName("a window that runs out with the body still there is a FAILED escape")
    void aWindowThatMovesNothingIsReportedFailed() {
        // 2026-08-04: every window of the frozen session read `wlk dir N`, `froze N`
        // and `why wedge N` with N == the walking tick count — twenty ticks of walk
        // that moved the body exactly nowhere, then twenty-five of mining that broke
        // nothing, then the same escape armed again, for the whole session. The walk
        // could not move: the escape's target resolves through miningSpotFor to a
        // stand spot the body is ALREADY on, and Walker.moveToward releases every key
        // and returns as soon as it is within half a block of one. So the bet the
        // escape makes — "these ticks buy a better face somewhere else" — was not on
        // offer, and nothing noticed it losing.
        WedgeEscapeLatch latch = new WedgeEscapeLatch();
        latch.arm(3, 0, 0);
        assertFalse(latch.failed(), "a running escape has not lost yet");
        latch.tick(0, 0);
        latch.tick(0, 0);
        assertFalse(latch.failed());
        latch.tick(0, 0);
        assertTrue(latch.failed(), "the window ran out at the arming spot: the walk bought nothing");
    }

    @Test
    @DisplayName("an escape that worked is not reported failed")
    void aRelocatingEscapeIsNotFailed() {
        WedgeEscapeLatch latch = new WedgeEscapeLatch();
        latch.arm(20, 0, 0);
        latch.tick(1.2, 0);
        assertTrue(latch.mayResumeMining());
        assertFalse(latch.failed());
    }

    @Test
    @DisplayName("arming a fresh escape forgets the last one's verdict")
    void armingClearsTheVerdict() {
        // The caller reads failed() at the stall, BEFORE arming, so the flag has to
        // describe the escape that just ended and not the one about to start.
        WedgeEscapeLatch latch = new WedgeEscapeLatch();
        latch.arm(1, 0, 0);
        latch.tick(0, 0);
        assertTrue(latch.failed());
        latch.arm(3, 5, 5);
        assertFalse(latch.failed());
    }

    @Test
    @DisplayName("a real break forgets the verdict too")
    void breakClearsTheVerdict() {
        WedgeEscapeLatch latch = new WedgeEscapeLatch();
        latch.arm(1, 0, 0);
        latch.tick(0, 0);
        assertTrue(latch.failed());
        latch.clear();
        assertFalse(latch.failed(), "breaking blocks again is proof the miner is not wedged");
    }

    @Test
    @DisplayName("the latch and the fuse agree on what getting somewhere means")
    void relocationBarMatchesTheFuse() {
        // They must not drift apart, and the latch's bar must never be the higher of
        // the two: the fuse DISARMS at its own threshold, so a latch that kept barring
        // past that point would leave exactly the un-exitable window this pair closes.
        assertTrue(WedgeEscapeLatch.RELOCATED_SQ <= TurnVetoFuse.MOVED_SQ,
            "a latch bar above the fuse's re-opens the un-exitable escape window");
    }
}
