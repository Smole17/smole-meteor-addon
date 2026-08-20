package ru.smole.addon.protocol;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The mirror has to agree with Grim arithmetically, or its readout is worse than none:
 * a number that looks like Grim's and is not one would be read as evidence.
 *
 * <p>The damage figures are this mine's: calcite at 1.11 damage per tick (diamond pickaxe,
 * Efficiency IV, on the ground) and 0.222 airborne, which is the same number divided by the
 * five {@code Player.getDestroySpeed} applies off the ground.
 */
class FastBreakWatchTest {

    private static final double GROUNDED = 1.11;   // ceil(1/1.11) = 1 tick  -> predicted 50ms
    private static final double AIRBORNE = 0.222;  // ceil(1/0.222) = 5 ticks -> predicted 250ms

    // --- the delay half (START): 300 ms between breaks ---------------------

    @Test
    void a_start_long_after_the_last_finish_decays_the_delay_balance() {
        FastBreakWatch w = new FastBreakWatch();
        w.start(1_000, GROUNDED);
        w.finish(1_050);
        w.start(1_100, GROUNDED);          // 50ms after the finish: +250
        w.finish(1_150);
        w.start(2_000, GROUNDED);          // 850ms after: decay

        assertEquals(250 * 0.9, w.delayBalanceMs(), 1e-9);
    }

    @Test
    void starts_crowding_a_finish_accumulate_until_they_flag() {
        FastBreakWatch w = new FastBreakWatch();
        long t = 1_000;
        for (int i = 0; i < 6; i++) {      // +250 each: 250, 500, 750, 1000, 1250 -> flags
            w.start(t, GROUNDED);
            w.finish(t + 50);
            t += 100;                      // the next start is 50ms after this finish
        }
        assertTrue(w.delayFlags() > 0, "six breaks 50ms apart is what FastBreak's delay half is for");
    }

    // --- the break half (FINISH): the block came off faster than the tool allows ---

    @Test
    void a_grind_that_takes_the_time_the_tool_predicts_never_accumulates() {
        FastBreakWatch w = new FastBreakWatch();
        w.start(1_000, AIRBORNE);          // predicted 250ms
        w.finish(1_250);                   // real 250ms -> diff 0 -> decay
        assertEquals(0.0, w.breakBalanceMs(), 1e-9);
        assertEquals(0, w.breakFlags());
    }

    /**
     * The hypothesis this class exists to test. Grim keeps ONE break context — one
     * {@code startBreak}, one {@code maximumBlockDamage} — and every START_DIGGING
     * overwrites both. A named break landing between a grind's start and its finish
     * therefore re-times the grind: Grim measures it from OUR start.
     */
    @Test
    void a_named_start_inside_a_grind_makes_the_grind_look_instant() {
        FastBreakWatch w = new FastBreakWatch();
        w.start(1_000, AIRBORNE);          // vanilla opens a 5-tick grind
        w.start(1_198, GROUNDED);          // our named break, 2ms before the finish flushes
        w.finish(1_200);                   // predicted 50 (ours), real 2 -> diff 48

        assertEquals(48.0, w.lastDiffMs(), 1e-9);
        assertEquals(48.0, w.breakBalanceMs(), 1e-9);
    }

    @Test
    void the_same_hit_one_tick_earlier_reads_as_the_206ms_alert() {
        FastBreakWatch w = new FastBreakWatch();
        w.start(1_000, GROUNDED);
        w.finish(1_050);
        w.start(1_100, AIRBORNE);          // vanilla opens the grind: predicted 250
        w.finish(1_144);                   // real 44 -> diff 206

        assertEquals(206.0, w.lastDiffMs(), 1e-9);
    }

    @Test
    void enough_re_timed_grinds_flag() {
        FastBreakWatch w = new FastBreakWatch();
        long t = 1_000;
        for (int i = 0; i < 30; i++) {
            w.start(t, AIRBORNE);
            w.start(t + 198, GROUNDED);
            w.finish(t + 200);
            t += 1_000;                    // far apart, so the delay half never contributes
        }
        assertTrue(w.breakFlags() > 0, "48ms of advantage 21 times over is more than a second");
        assertEquals(0, w.delayFlags(), "the delay half must not be what fired");
    }

    // --- the details that decide whether the mirror is a mirror ------------

    @Test
    void the_first_break_of_a_session_is_credited_one_tick() {
        // startBreak = now - (targetBlockPosition == null ? 50 : 0), which is Grim's own "???".
        FastBreakWatch w = new FastBreakWatch();
        w.start(1_000, GROUNDED);
        w.finish(1_000);                   // real 50, not 0 -> predicted 50 -> diff 0
        assertEquals(0.0, w.lastDiffMs(), 1e-9);

        // ...and the credit is spent: the very same pair now reads as 50ms of advantage.
        w.start(2_000, GROUNDED);
        w.finish(2_000);
        assertEquals(50.0, w.lastDiffMs(), 1e-9);
    }

    @Test
    void a_finish_with_no_start_before_it_is_ignored() {
        FastBreakWatch w = new FastBreakWatch();
        w.finish(1_000);
        assertEquals(0.0, w.breakBalanceMs(), 1e-9);
        assertEquals(0, w.breakFlags());
    }

    /**
     * The clamp runs BEFORE the branch that grows the break balance, so the value that
     * flags is one whole diff above the ceiling — which is why the live alert read
     * {@code balance=1206.0ms} against a threshold of 1000. The delay half clamps last and
     * really is bounded. Both are Grim's, and a mirror that tidied either would report a
     * number the server never prints.
     */
    @Test
    void the_break_balance_overshoots_the_clamp_by_one_diff_and_the_delay_balance_does_not() {
        FastBreakWatch w = new FastBreakWatch();
        long t = 1_000;
        for (int i = 0; i < 200; i++) {
            w.start(t, AIRBORNE);
            w.start(t + 198, GROUNDED);
            w.finish(t + 200);
            t += 300;
        }
        assertEquals(FastBreakWatch.FLAG_MS + w.lastDiffMs(), w.breakBalanceMs(), 1e-9);
        assertTrue(w.delayBalanceMs() <= FastBreakWatch.FLAG_MS + 1e-9);
    }

    @Test
    void a_finish_stamps_the_next_break_window() {
        // lastFinishBreak = startBreak = now, so a finish is also a start for timing.
        FastBreakWatch w = new FastBreakWatch();
        w.start(1_000, GROUNDED);
        w.finish(1_050);
        w.finish(1_052);                   // no start between: measured from the last finish
        assertEquals(48.0, w.lastDiffMs(), 1e-9);
    }

    @Test
    void a_swing_raises_the_predicted_speed_but_never_lowers_it() {
        FastBreakWatch w = new FastBreakWatch();
        w.start(0, GROUNDED);              // spend the first-break credit
        w.finish(50);
        w.start(1_000, AIRBORNE);          // predicted 250
        w.swing(GROUNDED);                 // the body landed: predicted 50
        w.swing(AIRBORNE);                 // ...and left again; Grim keeps the maximum
        w.finish(1_050);                   // real 50 against predicted 50
        assertEquals(0.0, w.lastDiffMs(), 1e-9);
    }
}
