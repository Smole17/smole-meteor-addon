package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The descent that no brake was watching, reported 2026-08-22 as «слишком активно спускает
 * вниз, хотя может копать массив не спускаясь. Массивов прилично».
 *
 * <p>The session that named it ({@code latest.log}, 12:57:57-13:01:19) sank from Y 110 to
 * Y 97 in three and a half minutes with every mass-aware brake reading fully engaged:
 *
 * <pre>  depth 21/16 c100% | dwell 45/60 dw100% wh100% | dsc u1/0 now0 lvl678  </pre>
 *
 * <p>The cap at 100% of ticks and five layers past its own limit; the walk-before-descend
 * veto at 100%; the descend trigger never once in 154 windows. All three govern BREAKING the
 * block in the body's own column, and the body had stopped going down that way — window
 * 13:01:08 reads {@code (down 0 / flat 15)} with {@code dY -1.0 Yrng 1.0 air 0% jmp 0}: not
 * one block broken below the feet, and a layer lost anyway. The body walked into the ring
 * hole {@link FloorScopePolicy} leaves open, and that walk is paced by {@link StepDownPolicy},
 * whose only input was the {@code layer-dwell-ticks} clock.
 */
class StepPacePolicyTest {

    private static final int DWELL = 60;   // the operator default

    // ------------------------------------------------------- never weaker than the column

    @Test
    void the_columns_own_pace_is_never_shortened() {
        // The column's dwell folds in the unconditional burst gap and the reach-scoped
        // release. Answering "step" while the column is still braked would make the body
        // the fastest way down, which is the defect restated.
        assertTrue(StepPacePolicy.held(0, DWELL, true, false));
    }

    // -------------------------------------------------------------------- the walk hold

    @Test
    void a_mass_worth_walking_to_holds_the_body_where_it_stands() {
        // The reported bug in one assertion. `walk-before-descend` already promises exactly
        // this — "the bot walks over and mines it instead of taking the ground out from
        // under itself" — and until now that promise reached the sinking column only. The
        // operator's dwell is served and the body steps down anyway.
        assertTrue(StepPacePolicy.held(DWELL, DWELL, false, true));
    }

    @Test
    void nothing_beside_the_body_is_no_reason_to_stay() {
        // 13% of the reported session's windows, and the ones where descending is the work.
        assertFalse(StepPacePolicy.held(DWELL, DWELL, false, false));
    }

    // ------------------------------------------------------------------- the ceiling

    @Test
    void the_hold_always_expires() {
        // The one property separating this from the two reverted attempts. The walk hold is
        // self-clearing by design — a mass the body cannot reach is written off by the walk
        // exclusions — but "by design" is not "provably", and a body that cannot step down
        // is a body that sidles around every one-block drop (see StepDownPolicy).
        int ceiling = DWELL * StepPacePolicy.MAX_DWELL_MULTIPLE;
        assertTrue(StepPacePolicy.held(ceiling - 1, DWELL, false, true));
        assertFalse(StepPacePolicy.held(ceiling, DWELL, false, true));
    }

    @Test
    void the_ceiling_is_a_multiple_of_the_knob_the_operator_already_sets() {
        // No second pace setting: `layer-dwell-ticks` already says how long a layer is worth
        // working, and this scales with it.
        assertTrue(StepPacePolicy.MAX_DWELL_MULTIPLE > 1, "a multiple of 1 is no change at all");
        assertTrue(StepPacePolicy.held(2 * DWELL, DWELL, false, true),
            "the operator's own dwell must not be the ceiling");
    }

    // ---------------------------------------------------------------------- the knob off

    @Test
    void the_brake_off_is_todays_behaviour_bit_for_bit() {
        // `layer-dwell-ticks` 0 disables the pace everywhere else (LayerDwellPolicy#held);
        // a hold that survived it would be a brake the operator cannot turn off.
        assertFalse(StepPacePolicy.held(0, 0, false, true));
    }
}
