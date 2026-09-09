package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The thresholds are read off the measured distribution of zero-break runs, not chosen.
 * See {@link WalkFutilityPolicy} for the derivation.
 */
class WalkFutilityPolicyTest {

    @Test
    void a_fresh_break_is_never_futile() {
        assertFalse(WalkFutilityPolicy.escaping(0, 0));
    }

    @Test
    void an_ordinary_approach_is_left_alone() {
        // The 4th-longest zero-break run across 1446 measured windows was 12 s and every
        // shorter one was 7 s or less — those are walks to a distant mass, not strands.
        assertFalse(WalkFutilityPolicy.escaping(140, 0));   // 7 s
        assertFalse(WalkFutilityPolicy.escaping(199, 0));
    }

    @Test
    void ten_dry_seconds_is_a_strand() {
        assertTrue(WalkFutilityPolicy.escaping(WalkFutilityPolicy.DRY_TICKS, 0));
        assertTrue(WalkFutilityPolicy.escaping(5300, 0));   // the measured 265 s dead run
    }

    @Test
    void mining_ticks_do_not_excuse_a_dry_run() {
        // The 63 s dead run carried 32 mining ticks and the 134 s one carried 34. State is
        // deliberately not an input: only a BREAK resets the clock, because only a break is
        // evidence the module is producing.
        assertTrue(WalkFutilityPolicy.escaping(1260, 0));
    }

    @Test
    void the_escape_is_bounded_by_the_same_budget_the_depth_trigger_uses() {
        int budget = StrandedEscapePolicy.ESCAPE_BUDGET_TICKS;
        assertTrue(WalkFutilityPolicy.escaping(5300, budget - 1));
        assertFalse(WalkFutilityPolicy.escaping(5300, budget));
    }

    @Test
    void a_spent_budget_re_arms_so_a_long_strand_keeps_being_answered() {
        int budget = StrandedEscapePolicy.ESCAPE_BUDGET_TICKS;
        assertFalse(WalkFutilityPolicy.exhausted(5300, budget - 1));
        assertTrue(WalkFutilityPolicy.exhausted(5300, budget));
    }

    @Test
    void nothing_is_exhausted_before_the_dry_threshold_is_even_met() {
        assertFalse(WalkFutilityPolicy.exhausted(10, StrandedEscapePolicy.ESCAPE_BUDGET_TICKS));
    }

    @Test
    void a_longer_dry_threshold_holds_the_escape_off_past_the_mines_own() {
        // The forager's breaks are chat credits, so a whole approach can pass without one.
        int dry = 500;
        assertFalse(WalkFutilityPolicy.escaping(WalkFutilityPolicy.DRY_TICKS, 0, dry));
        assertFalse(WalkFutilityPolicy.escaping(dry - 1, 0, dry));
        assertTrue(WalkFutilityPolicy.escaping(dry, 0, dry));
        assertFalse(WalkFutilityPolicy.exhausted(WalkFutilityPolicy.DRY_TICKS,
            StrandedEscapePolicy.ESCAPE_BUDGET_TICKS, dry));
        assertTrue(WalkFutilityPolicy.exhausted(dry, StrandedEscapePolicy.ESCAPE_BUDGET_TICKS, dry));
    }

    @Test
    void the_two_argument_form_is_the_three_argument_form_at_the_mines_threshold() {
        int budget = StrandedEscapePolicy.ESCAPE_BUDGET_TICKS;
        for (int ticks : new int[] {0, 199, WalkFutilityPolicy.DRY_TICKS, 5300}) {
            for (int spent : new int[] {0, budget - 1, budget}) {
                assertEquals(WalkFutilityPolicy.escaping(ticks, spent),
                    WalkFutilityPolicy.escaping(ticks, spent, WalkFutilityPolicy.DRY_TICKS));
                assertEquals(WalkFutilityPolicy.exhausted(ticks, spent),
                    WalkFutilityPolicy.exhausted(ticks, spent, WalkFutilityPolicy.DRY_TICKS));
            }
        }
    }
}
