package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LayerClearPolicyTest {

    /** Mirrors LayerPlanner.LAYER_CLEARED_SETTLE_TICKS. */
    private static final int SETTLE = 10;

    // --- trackBaseline ---------------------------------------------------

    @Test
    void the_first_census_of_a_band_becomes_its_baseline() {
        assertEquals(400, LayerClearPolicy.trackBaseline(LayerClearPolicy.UNSET, 400));
    }

    @Test
    void an_empty_band_is_a_legitimate_baseline() {
        assertEquals(0, LayerClearPolicy.trackBaseline(LayerClearPolicy.UNSET, 0));
    }

    @Test
    void mining_the_band_down_leaves_the_baseline_alone() {
        assertEquals(400, LayerClearPolicy.trackBaseline(400, 399));
        assertEquals(400, LayerClearPolicy.trackBaseline(400, 0));
    }

    @Test
    void a_band_that_grows_raises_its_baseline() {
        assertEquals(500, LayerClearPolicy.trackBaseline(400, 500));
    }

    // --- regenerated -----------------------------------------------------

    @Test
    void mining_down_is_not_a_regeneration() {
        assertFalse(LayerClearPolicy.regenerated(400, 399));
        assertFalse(LayerClearPolicy.regenerated(400, 400));
    }

    @Test
    void a_band_that_holds_more_than_its_baseline_regenerated() {
        assertTrue(LayerClearPolicy.regenerated(400, 401));
    }

    @Test
    void an_unset_baseline_is_never_a_regeneration() {
        assertFalse(LayerClearPolicy.regenerated(LayerClearPolicy.UNSET, 400));
    }

    /**
     * The wake-up case. A band written off with a remnant re-baselines to that
     * remnant, so a refill reads as growth. Without that re-baseline the refill
     * would only reach the ORIGINAL baseline, never exceed it, and the miner
     * would wait out a full mine forever.
     */
    @Test
    void a_written_off_band_wakes_up_when_it_refills() {
        int baselineAtExhaustion = 100; // the remnant left behind
        assertTrue(LayerClearPolicy.regenerated(baselineAtExhaustion, 400));
    }

    // --- cleared ---------------------------------------------------------

    @Test
    void below_the_threshold_the_band_is_not_cleared() {
        assertFalse(LayerClearPolicy.cleared(400, 101, 75)); // 74.75% mined
    }

    @Test
    void at_or_past_the_threshold_the_band_is_cleared() {
        assertTrue(LayerClearPolicy.cleared(400, 100, 75)); // exactly 75%
        assertTrue(LayerClearPolicy.cleared(400, 40, 75));
    }

    /** 100 must reproduce the old behaviour exactly: only an empty band counts. */
    @Test
    void a_hundred_percent_means_mine_it_clean() {
        assertFalse(LayerClearPolicy.cleared(400, 1, 100));
        assertTrue(LayerClearPolicy.cleared(400, 0, 100));
    }

    /** 0 is a legitimate fastest-descent mode, not a degenerate one. */
    @Test
    void zero_percent_clears_the_band_the_moment_it_is_measured() {
        assertTrue(LayerClearPolicy.cleared(400, 400, 0));
    }

    @Test
    void an_empty_or_unset_baseline_is_never_cleared() {
        assertFalse(LayerClearPolicy.cleared(0, 0, 75));
        assertFalse(LayerClearPolicy.cleared(LayerClearPolicy.UNSET, 0, 75));
    }

    /** A regenerated band has mined a negative amount; it must not read as done,
     *  not even at a zero threshold. */
    @Test
    void a_band_that_grew_past_its_baseline_is_not_cleared() {
        assertFalse(LayerClearPolicy.cleared(400, 401, 0));
        assertFalse(LayerClearPolicy.cleared(400, 401, 75));
    }

    /** Pins the long arithmetic: done in int, (baseline - remaining) * 100 wraps
     *  negative past ~21 million and a finished band would read as unfinished. */
    @Test
    void a_huge_band_does_not_overflow() {
        assertTrue(LayerClearPolicy.cleared(30_000_000, 0, 75));
        assertFalse(LayerClearPolicy.cleared(30_000_000, 29_000_000, 75));
    }

    // --- settle ----------------------------------------------------------

    @Test
    void the_settle_counter_only_runs_while_cleared_and_starved() {
        assertEquals(1, LayerClearPolicy.settle(0, true, false));
        assertEquals(2, LayerClearPolicy.settle(1, true, false));
    }

    @Test
    void a_workable_block_in_reach_resets_the_settle_counter() {
        assertEquals(0, LayerClearPolicy.settle(9, true, true));
    }

    @Test
    void a_band_below_the_threshold_resets_the_settle_counter() {
        assertEquals(0, LayerClearPolicy.settle(9, false, false));
    }

    @Test
    void the_band_is_left_behind_after_exactly_ten_settled_ticks() {
        int ticks = 0;
        for (int i = 0; i < SETTLE; i++) {
            assertTrue(ticks < SETTLE, "must not reach the threshold early");
            ticks = LayerClearPolicy.settle(ticks, true, false);
        }
        assertEquals(SETTLE, ticks);
    }

    // --- writesOff -------------------------------------------------------

    /**
     * The regression of 2026-08-04. Every path out of a band went through one
     * {@code retireAndAdvance()} that wrote the band off, so a THREE-SECOND local
     * starvation — nothing within arm's reach of where the body happened to be
     * standing — killed the whole band across the whole box, permanently. The
     * field log caught it: {@code layer 1/7 19%/40 ret1} against a threshold of
     * 40, a band 81% intact and never mined again.
     *
     * <p>Only the threshold decides a write-off, because only the threshold is a
     * statement about the BAND. The watchdogs are statements about where the body
     * is standing, and a body can walk.
     */
    @Test
    void only_the_clear_percent_writes_a_band_off() {
        assertTrue(BandExit.CLEARED.writesOff());
    }

    @Test
    void a_starved_band_is_not_written_off() {
        assertFalse(BandExit.STARVED.writesOff());
    }

    @Test
    void a_dead_trek_does_not_write_the_band_off() {
        assertFalse(BandExit.TREKKED.writesOff());
    }

    /** An empty band needs no write-off — it has nothing to come back for, and if
     *  the mine refills it, it is worth having again. */
    @Test
    void an_empty_band_is_not_written_off() {
        assertFalse(BandExit.EMPTY.writesOff());
    }

    // --- the relocation cooldown -----------------------------------------

    /**
     * What stops the bounce the write-off used to stop. A band left because the
     * body was stuck in a corner still holds mass and still sits nearest, so the
     * picker would take it straight back and starve again. Holding it out for a
     * few seconds breaks the loop without losing the mass.
     */
    @Test
    void a_band_left_for_position_is_held_out_while_it_cools() {
        assertFalse(LayerClearPolicy.pickable(false, LayerClearPolicy.RELOCATE_COOLDOWN_TICKS));
    }

    @Test
    void the_cooldown_runs_out_and_hands_the_band_back() {
        int ticks = LayerClearPolicy.RELOCATE_COOLDOWN_TICKS;
        for (int i = 0; i < LayerClearPolicy.RELOCATE_COOLDOWN_TICKS; i++) {
            assertFalse(LayerClearPolicy.pickable(false, ticks), "handed back early");
            ticks = LayerClearPolicy.coolDown(ticks);
        }
        assertEquals(0, ticks);
        assertTrue(LayerClearPolicy.pickable(false, ticks));
    }

    @Test
    void the_cooldown_never_runs_negative() {
        assertEquals(0, LayerClearPolicy.coolDown(0));
        assertEquals(0, LayerClearPolicy.coolDown(-5));
    }

    /** A deliberate write-off outranks the clock: a cold retired band stays gone,
     *  or the miner would turn round and climb after the remnants it chose to leave. */
    @Test
    void a_written_off_band_is_never_pickable_however_cold() {
        assertFalse(LayerClearPolicy.pickable(true, 0));
    }

    // --- liftedOffBand ---------------------------------------------------

    @Test
    void a_teleport_above_the_band_is_a_lift() {
        assertTrue(LayerClearPolicy.liftedOffBand(70, 60, 4));
    }

    @Test
    void standing_at_or_inside_the_tolerance_is_not_a_lift() {
        assertFalse(LayerClearPolicy.liftedOffBand(64, 60, 4));
        assertFalse(LayerClearPolicy.liftedOffBand(61, 60, 4));
        assertFalse(LayerClearPolicy.liftedOffBand(60, 60, 4));
    }

    @Test
    void falling_is_never_a_lift_however_far() {
        assertFalse(LayerClearPolicy.liftedOffBand(10, 60, 4));
        assertFalse(LayerClearPolicy.liftedOffBand(-40, 60, 4));
    }
}
