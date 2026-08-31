package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the SERVER actually grants for a block, against what the tool in hand predicts.
 *
 * <p>Measured 2026-08-31 over 1785 diag windows of a red/yellow wool mine worked with
 * shears. The client's own {@code getDestroyProgress} put every block at 24 ticks —
 * {@code 1/(0.8*30)}, shears' default mining speed, the wool rule not applying — and the
 * blocks broke in 3.05 mining ticks flat. At the moment each one vanished the client had
 * paid 13% of the progress it believed it owed. Nothing the client did broke them: the
 * START_DESTROY_BLOCK packet went out and the server took the block.
 *
 * <p>That gap is not cosmetic. Every policy that decides how the head behaves is keyed on
 * {@code breakTicks}: {@link AimCommitPolicy} parks the head on a block it believes needs
 * 24 ticks, {@link SweepChainPolicy} refuses to chain through blocks it cannot cross in
 * one, {@link LatchCostPolicy} prices leaving one at 23 ticks of turn. With a 24 in hand
 * the module waits out a grind that already finished — the head moved 9.2 degrees per
 * mining tick out of the 45 the setting allows.
 *
 * <p>So the tool's prediction is a starting guess, and the breaks themselves are the
 * evidence. The statistic is the FASTEST TENTH, not the median, because the dwell being
 * measured is partly the module's own hesitation: a block that ever breaks in one tick
 * can always break in one tick, and the median only says how long the module happened to
 * sit there. Refusals push the other way, so a mine that stops granting is un-learned.
 */
class BreakGrantWatchTest {

    private static final int WOOL = 35;
    private static final int STONE = 1;

    /** The tool's answer for wool with shears on the mine this was measured on. */
    private static final int PREDICTED = 24;

    private static void grant(BreakGrantWatch w, int key, int ticks, int n) {
        for (int i = 0; i < n; i++) w.onBreak(key, ticks, PREDICTED);
    }

    @Test
    @DisplayName("with nothing observed the tool's prediction stands")
    void unobservedKeepsThePrediction() {
        BreakGrantWatch w = new BreakGrantWatch();
        assertEquals(PREDICTED, w.effective(WOOL, PREDICTED));
        assertFalse(w.granted(WOOL, PREDICTED));
    }

    @Test
    @DisplayName("one lucky break proves nothing")
    void oneSampleIsNotEvidence() {
        BreakGrantWatch w = new BreakGrantWatch();
        w.onBreak(WOOL, 1, PREDICTED);
        assertEquals(PREDICTED, w.effective(WOOL, PREDICTED));
    }

    @Test
    @DisplayName("a window of one-tick breaks is learned as one tick")
    void consistentGrantsAreLearned() {
        BreakGrantWatch w = new BreakGrantWatch();
        grant(w, WOOL, 1, BreakGrantWatch.MIN_SAMPLES);
        assertEquals(1, w.effective(WOOL, PREDICTED));
        assertTrue(w.granted(WOOL, PREDICTED));
    }

    @Test
    @DisplayName("the fastest tenth is what counts, not the median the module's own dwell sets")
    void theFastTailIsTheSignal() {
        BreakGrantWatch w = new BreakGrantWatch();
        // Nine ticks of parking for every one break that got out in a single tick: the
        // median says nine, and nine is the module hesitating, not the server refusing.
        for (int i = 0; i < BreakGrantWatch.WINDOW; i++) {
            w.onBreak(WOOL, i % 10 == 0 ? 1 : 9, PREDICTED);
        }
        assertEquals(1, w.effective(WOOL, PREDICTED));
    }

    @Test
    @DisplayName("a block the tool really does grind keeps its prediction")
    void aRealGrindIsNotLearnedAway() {
        BreakGrantWatch w = new BreakGrantWatch();
        grant(w, WOOL, PREDICTED, BreakGrantWatch.WINDOW);
        assertEquals(PREDICTED, w.effective(WOOL, PREDICTED));
        assertFalse(w.granted(WOOL, PREDICTED));
    }

    @Test
    @DisplayName("the estimate never drops below the one tick a packet costs")
    void neverBelowOneTick() {
        BreakGrantWatch w = new BreakGrantWatch();
        grant(w, WOOL, 0, BreakGrantWatch.WINDOW);
        assertEquals(1, w.effective(WOOL, PREDICTED));
    }

    @Test
    @DisplayName("the estimate never rises above the prediction — slow dwell is the module, not the block")
    void neverAboveThePrediction() {
        BreakGrantWatch w = new BreakGrantWatch();
        grant(w, WOOL, 500, BreakGrantWatch.WINDOW);
        assertEquals(PREDICTED, w.effective(WOOL, PREDICTED));
    }

    @Test
    @DisplayName("one block held and not taken wipes what a whole window taught")
    void oneRefusalUnlearnsAGrant() {
        BreakGrantWatch w = new BreakGrantWatch();
        grant(w, WOOL, 1, BreakGrantWatch.WINDOW);
        assertTrue(w.granted(WOOL, PREDICTED));

        w.onRefusal(WOOL, PREDICTED);
        assertEquals(PREDICTED, w.effective(WOOL, PREDICTED));
        assertFalse(w.granted(WOOL, PREDICTED));
        assertEquals(1, w.samples(WOOL), "the refusal itself is the only thing left");
    }

    @Test
    @DisplayName("a wiped key is learned again from a fresh window, not from what was left")
    void aWipedKeyRelearns() {
        BreakGrantWatch w = new BreakGrantWatch();
        grant(w, WOOL, 1, BreakGrantWatch.WINDOW);
        w.onRefusal(WOOL, PREDICTED);

        grant(w, WOOL, 1, BreakGrantWatch.MIN_SAMPLES - 2);
        assertEquals(PREDICTED, w.effective(WOOL, PREDICTED),
            "the refusal still counts against the fastest tenth");
        grant(w, WOOL, 1, BreakGrantWatch.WINDOW);
        assertEquals(1, w.effective(WOOL, PREDICTED));
    }

    @Test
    @DisplayName("the window forgets, so a mine that changes its mind is followed")
    void theWindowForgets() {
        BreakGrantWatch w = new BreakGrantWatch();
        grant(w, WOOL, PREDICTED, BreakGrantWatch.WINDOW * 2);
        assertFalse(w.granted(WOOL, PREDICTED));
        grant(w, WOOL, 1, BreakGrantWatch.WINDOW);
        assertEquals(1, w.effective(WOOL, PREDICTED));
    }

    @Test
    @DisplayName("what one block type does says nothing about another")
    void keysAreIndependent() {
        BreakGrantWatch w = new BreakGrantWatch();
        grant(w, WOOL, 1, BreakGrantWatch.WINDOW);
        assertEquals(1, w.effective(WOOL, PREDICTED));
        assertEquals(PREDICTED, w.effective(STONE, PREDICTED));
    }

    @Test
    @DisplayName("a prediction of one tick is already the floor and cannot be improved on")
    void oneShotPredictionIsUntouched() {
        BreakGrantWatch w = new BreakGrantWatch();
        grant(w, WOOL, 1, BreakGrantWatch.WINDOW);
        assertEquals(1, w.effective(WOOL, 1));
        assertFalse(w.granted(WOOL, 1), "matching the tool is not a grant");
    }

    @Test
    @DisplayName("a nonsense prediction still yields a usable tick count")
    void degeneratePredictionsStayFinite() {
        BreakGrantWatch w = new BreakGrantWatch();
        assertEquals(1, w.effective(WOOL, 0));
        assertEquals(1, w.effective(WOOL, -5));
        grant(w, WOOL, 1, BreakGrantWatch.WINDOW);
        assertEquals(1, w.effective(WOOL, -5));
    }

    @Test
    @DisplayName("a world change forgets a mine's rules")
    void resetForgets() {
        BreakGrantWatch w = new BreakGrantWatch();
        grant(w, WOOL, 1, BreakGrantWatch.WINDOW);
        w.reset();
        assertEquals(PREDICTED, w.effective(WOOL, PREDICTED));
        assertEquals(0, w.samples(WOOL));
    }

    @Test
    @DisplayName("the wool mine as measured: 24 predicted, granted in one")
    void theMeasuredMine() {
        BreakGrantWatch w = new BreakGrantWatch();
        // The dwell actually recorded: mostly two and three ticks of parking, one in six
        // getting out in a single tick because the head had already moved on.
        int[] dwell = {3, 2, 3, 1, 2, 4, 3, 2, 1, 3, 2, 2, 3, 1, 2, 3, 2, 4, 1, 2};
        for (int d : dwell) w.onBreak(WOOL, d, PREDICTED);
        assertEquals(1, w.effective(WOOL, PREDICTED));
        assertEquals(20.0, 20.0 / w.effective(WOOL, PREDICTED), 1e-9,
            "one tick a block is twenty blocks a second");
    }
}
