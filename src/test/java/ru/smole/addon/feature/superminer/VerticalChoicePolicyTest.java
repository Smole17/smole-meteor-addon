package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ru.smole.addon.feature.superminer.VerticalChoicePolicy.Choice;

/**
 * The vertical verdict. Every rule of the table, plus the two claims the whole design rests on
 * and that no in-game session can prove: that UP outranks DOWN, and that a uniform wall ties.
 */
class VerticalChoicePolicyTest {

    // ------------------------------------------------------------------ rule 1: the pace

    @Test
    void the_dwell_outranks_every_other_reason_to_move() {
        // The shared pace, and the anti-elevator hysteresis: LayerDwellPolicy.track restarts the
        // layer clock on ANY change of feet Y, upward included, so a completed climb shuts the
        // next one for the same window. Nothing may reach around it.
        assertEquals(Choice.STAY, VerticalChoicePolicy.choose(
            true, true, true, 5, 99, 0, 0));
    }

    // ------------------------------------------------------------------ rule 2: the cap

    @Test
    void the_depth_cap_becomes_a_trampoline() {
        // The cap already refuses the floor and had nothing to escalate to, so the miner ground
        // the band until the starvation valve let it sink anyway. Now the cap says "up".
        assertEquals(Choice.UP, VerticalChoicePolicy.choose(
            false, true, false, 5, 0, 99, 99));
    }

    // ------------------------------------------------------------------ rule 3: the mine top

    @Test
    void at_the_top_of_the_mine_it_never_climbs() {
        // depth <= 0 means the feet are at or above the tracked mine top. There is nothing
        // overhead to climb into, however the mass reads.
        assertEquals(Choice.STAY, VerticalChoicePolicy.choose(
            false, false, false, 0, 99, 0, 0));
        assertEquals(Choice.STAY, VerticalChoicePolicy.choose(
            false, false, false, -3, 99, 0, 0));
    }

    @Test
    void at_the_top_of_the_mine_the_descent_decision_still_stands() {
        assertEquals(Choice.DOWN, VerticalChoicePolicy.choose(
            false, false, true, 0, 99, 0, 0));
    }

    // ------------------------------------------------------------------ rule 4: the mass

    @Test
    void mass_overhead_wins_the_layer() {
        assertEquals(Choice.UP, VerticalChoicePolicy.choose(
            false, false, false, 3, 9, 2, 4));
    }

    @Test
    void up_outranks_down() {
        // The deleted veto, asserted. AscentGovernor used to return null outright whenever
        // descent.descendNow() held, so the two could never be compared: descent simply won.
        // Ordering UP above DOWN is the whole of "на уровне со спуском".
        assertEquals(Choice.UP, VerticalChoicePolicy.choose(
            false, false, true, 3, 9, 0, 0));
    }

    @Test
    void a_uniform_wall_ties_into_staying() {
        // The self-normalisation claim. Three bands of equal thickness over one disc means a
        // uniform mass lands in all three equally, whatever its magnitude — so the comparison
        // cannot saturate the way every threshold in this module's history has.
        for (int mass : new int[] {0, 1, 3, 40, 400}) {
            assertEquals(Choice.STAY, VerticalChoicePolicy.choose(
                false, false, false, 3, mass, mass, mass),
                "a uniform wall of " + mass + " must not move the body");
        }
    }

    @Test
    void losing_to_either_neighbour_is_losing() {
        // Strictly greater than BOTH. Beating the floor while tying the face means the face is
        // still worth mining; beating the face while tying the floor means going up buys nothing
        // the floor would not.
        assertEquals(Choice.STAY, VerticalChoicePolicy.choose(
            false, false, false, 3, 5, 5, 0));
        assertEquals(Choice.STAY, VerticalChoicePolicy.choose(
            false, false, false, 3, 5, 0, 5));
    }

    // ------------------------------------------------------------- rules 5 and 6: fall-through

    @Test
    void with_no_vertical_preference_the_descent_decision_stands() {
        assertEquals(Choice.DOWN, VerticalChoicePolicy.choose(
            false, false, true, 3, 0, 9, 9));
        assertEquals(Choice.STAY, VerticalChoicePolicy.choose(
            false, false, false, 3, 0, 9, 9));
    }

    // ------------------------------------------------------------------------ the words

    @Test
    void every_refusal_names_the_guard_that_actually_refused() {
        assertEquals(AscentStepPolicy.OFF_DWELL, VerticalChoicePolicy.refusalWord(true, 5));
        assertEquals(AscentStepPolicy.OFF_TOP, VerticalChoicePolicy.refusalWord(false, 0));
        assertEquals(AscentStepPolicy.OFF_TOP, VerticalChoicePolicy.refusalWord(false, -2));
        assertEquals(AscentStepPolicy.OFF_MASS, VerticalChoicePolicy.refusalWord(false, 5));
    }

    @Test
    void the_refusal_word_shares_the_choice_order() {
        // The one hazard of naming the cause in a second method: the two could drift, and a word
        // that names a guard which did not actually fire is worse than no word. Sweep the whole
        // small input space and assert that whenever the verdict is not UP, refusalWord names a
        // guard that is genuinely true.
        for (boolean dwelling : new boolean[] {false, true}) {
            for (boolean capped : new boolean[] {false, true}) {
                for (boolean descendNow : new boolean[] {false, true}) {
                    for (int depth : new int[] {-1, 0, 1, 5}) {
                        for (int up : new int[] {0, 5}) {
                            for (int here : new int[] {0, 5}) {
                                for (int down : new int[] {0, 5}) {
                                    Choice c = VerticalChoicePolicy.choose(
                                        dwelling, capped, descendNow, depth, up, here, down);
                                    if (c == Choice.UP) continue;
                                    String w = VerticalChoicePolicy.refusalWord(dwelling, depth);
                                    if (dwelling) {
                                        assertEquals(AscentStepPolicy.OFF_DWELL, w,
                                            "the dwell outranks every other cause");
                                    } else if (depth <= 0) {
                                        assertEquals(AscentStepPolicy.OFF_TOP, w,
                                            "at the mine top, the top is the cause");
                                    } else {
                                        assertEquals(AscentStepPolicy.OFF_MASS, w);
                                        assertTrue(up <= Math.max(here, down),
                                            "off:mass while the mass said up");
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
