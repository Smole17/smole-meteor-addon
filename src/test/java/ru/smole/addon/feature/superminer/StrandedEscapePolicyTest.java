package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Whether an empty candidate pool means "stop" or "climb out".
 *
 * <p><b>The measurement.</b> Over a 541-second session on 2026-08-19 the module spent 170
 * seconds — <b>31.4% of wall clock</b> — at 0.0 BPS in four runs of 58s, 55s, 43s and 14s. Split
 * by mine-regen cycle, one cycle mined 230 of its 244 seconds and another 96 of 96, while three
 * consecutive cycles in between mined 5, 27 and 13 seconds of 60, 85 and 56. The mine was not
 * worked out; the body was in the wrong place.
 *
 * <p>Every one of the four begins the same way: a fall of {@code dY -8.9} inside one window, the
 * scan set collapsing from over 1400 blocks to 4, and then {@code depth 10/5 c100%} — the body
 * ten blocks below the tracked cycle top against a {@code max-depth} of 5, with the descent cap
 * engaged for the whole window. {@code TargetSelector#sweepOnlyCrumbsLeft} then reads an empty
 * neighbourhood, the crumb-stop parks the module, and nothing moves again until the server's mine
 * reset teleports the player {@code dY +20.5} back to the top.
 *
 * <p><b>Why parking is the wrong answer to THIS empty pool.</b> The crumb-stop exists to stop the
 * module grinding scattered leftovers, which is a tell. That reasoning holds when the body is
 * standing where it belongs and the mass is gone. It inverts when the body has fallen out of its
 * own working band: standing still is precisely what cannot fix position, and the mechanism that
 * would — {@code AscentGovernor}, whose {@code VerticalChoicePolicy#choose} already answers
 * {@code UP} on {@code capped} alone — is switched off outside MINING, which is the state the
 * crumb-stop just forced. MINING needs candidates, candidates need the band, the band needs the
 * climb, and the climb needs MINING.
 *
 * <p>It is also the worse tell of the two. A character standing perfectly motionless for 58
 * seconds and then resuming at 17 BPS reads far louder than the crumbs it was avoiding.
 *
 * <p><b>The budget.</b> Not every strand has a way up — sheer walls, a pocket with nothing
 * carvable — and an escape that cannot succeed would spin for as long as the park it replaced.
 * So the escape is bounded and falls back to parking, which is the old behaviour and a safe one.
 */
class StrandedEscapePolicyTest {

    private static final int MAX_DEPTH = 5;

    @Test
    void inside_the_band_an_empty_pool_is_a_real_stop() {
        // The mass really is gone and the body is where it should be: park, as before.
        assertFalse(StrandedEscapePolicy.escaping(3, MAX_DEPTH, 0));
    }

    @Test
    void the_band_edge_is_a_strand_too() {
        // It was read as "the deepest LEGAL level, not an overshoot" and parked. Measured
        // 2026-08-20: `depth 16/16 c100%` held 96% of a 265-second run at 0.02 BPS. At the
        // edge the descent cap is engaged BY DEFINITION -- down is refused -- so a body with
        // nothing at that level is as stranded as one below it, and the one direction still
        // open is the one this unlocks.
        assertTrue(StrandedEscapePolicy.escaping(MAX_DEPTH, MAX_DEPTH, 0));
        // One short of the edge is still inside the band, where an empty pool is a real stop.
        assertFalse(StrandedEscapePolicy.escaping(MAX_DEPTH - 1, MAX_DEPTH, 0));
    }

    @Test
    void below_the_band_it_escapes() {
        // The measured case: depth 10 against a max of 5.
        assertTrue(StrandedEscapePolicy.escaping(10, MAX_DEPTH, 0));
    }

    @Test
    void one_block_below_the_band_is_already_an_overshoot() {
        assertTrue(StrandedEscapePolicy.escaping(MAX_DEPTH + 1, MAX_DEPTH, 0));
    }

    @Test
    void with_no_band_configured_there_is_nothing_to_be_below() {
        // max-depth 0 disables the cap entirely, so "below the band" has no meaning and the
        // old parking behaviour is the only correct one.
        assertFalse(StrandedEscapePolicy.escaping(40, 0, 0));
        assertFalse(StrandedEscapePolicy.escaping(40, -1, 0));
    }

    @Test
    void the_budget_bounds_an_escape_that_is_not_working() {
        int b = StrandedEscapePolicy.ESCAPE_BUDGET_TICKS;
        assertTrue(StrandedEscapePolicy.escaping(10, MAX_DEPTH, b - 1));
        assertFalse(StrandedEscapePolicy.escaping(10, MAX_DEPTH, b));
        assertFalse(StrandedEscapePolicy.escaping(10, MAX_DEPTH, b + 50));
    }

    @Test
    void the_budget_is_long_enough_for_a_climb_and_short_enough_to_bound_a_failure() {
        // A carve holds a 60-tick deadline and the body may need several columns; the mine
        // resets on the order of a minute. Ten seconds spends real attempts without turning a
        // failed escape into the same minute-long dead run it replaced.
        assertTrue(StrandedEscapePolicy.ESCAPE_BUDGET_TICKS >= 100);
        assertTrue(StrandedEscapePolicy.ESCAPE_BUDGET_TICKS <= 400);
    }
}
