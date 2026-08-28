package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The break gate asked half the below-feet rule, and the half it skipped was the one
 * that keeps the body on its layer.
 *
 * <p>Reported 2026-08-17: «когда SuperMiner вскапывает блок в ногах, он опускает голову
 * чуть вниз, вскапывает блок ниже ног перед собой и падает в эту дыру — спускается
 * непреднамеренно.»
 *
 * <p>{@code TargetSelector#stanceAllows} refused exactly that block — {@link FloorScopePolicy}
 * for the ring and {@link StepDownPolicy#mayMineFooting} for the footing of the cell the body
 * is creeping into — so nothing ever AIMED at it. The break gate asked only the first of the
 * two, so nothing ever stopped the sweep from BREAKING it: the attack key is held
 * continuously, the head is pitched down at a feet-level block anyway, and the tick that
 * block breaks the ray carries on into the cell behind it and lands on its floor. One graze
 * digs the pit; the creep walks in the moment the dwell lifts, and the miner is a layer down
 * with no descent decision behind it.
 *
 * <p>So the two must ask one question, and this is it.
 */
class BelowFeetPolicyTest {

    @Test
    void the_footing_of_the_cell_ahead_is_refused_while_the_dwell_holds() {
        // The reported bug, in one assertion — and note the descent permission is GRANTED
        // here: FloorScopePolicy alone returns true on its first line, which is precisely
        // why asking it alone was never enough.
        assertFalse(BelowFeetPolicy.mineable(true, false, 1, true, true, true));
    }

    @Test
    void the_footing_opens_the_moment_the_dwell_lifts() {
        // A step down is ordinary mining. The rule is a PACE, not a prohibition — a miner
        // that refuses to drop a block is broken in a new direction (see StepDownPolicy).
        assertTrue(BelowFeetPolicy.mineable(true, false, 1, true, false, true));
    }

    @Test
    void the_ring_off_the_body_s_path_stays_open() {
        // Deleting the low ring is what bored the 1x2 corridor. Only the path is spared.
        assertTrue(BelowFeetPolicy.mineable(false, false, 1, false, true, true));
    }

    @Test
    void the_sinking_column_stays_braked() {
        // FloorScopePolicy's half, unchanged: the brakes still own the player's own column.
        assertFalse(BelowFeetPolicy.mineable(false, true, 1, false, true, true));
    }

    @Test
    void a_refused_descent_still_refuses_the_deep_ring() {
        // Two deep beside the body is a climb ClimbPolicy will not make.
        assertFalse(BelowFeetPolicy.mineable(false, false, 2, false, false, true));
    }

    @Test
    void nothing_at_or_above_the_feet_is_ever_refused_here() {
        // These are descent brakes and nothing else; the wall in front is not their business.
        assertTrue(BelowFeetPolicy.mineable(false, true, 0, true, true, false));
        assertTrue(BelowFeetPolicy.mineable(false, true, -3, true, true, false));
    }


    @Test
    void the_shaft_is_refused_while_the_reach_still_holds_work_at_or_above_the_feet() {
        // Reported 2026-08-22: «SuperMiner модуль не должен копать на 7 ниже себя.» It never
        // reached for one block seven down — `range` caps at 6.0 and the eye sits 1.62 above
        // the feet, so that block is 7.62 away and was never a candidate. It sank there one
        // own-column step at a time, and this is the step.
        assertFalse(BelowFeetPolicy.mineable(true, true, 1, false, false, false));
        assertFalse(BelowFeetPolicy.mineable(true, false, 3, false, false, false));
    }

    @Test
    void the_reach_above_stops_mattering_once_it_is_empty() {
        // The same two decisions with the reach above spent: the floor is the work now.
        assertTrue(BelowFeetPolicy.mineable(true, true, 1, false, false, true));
        assertTrue(BelowFeetPolicy.mineable(true, false, 3, false, false, true));
    }

    @Test
    void the_deep_ring_is_never_charged_the_walk_path_rule() {
        // Only the layer immediately under the feet can be stepped into, so a granted
        // descent must hand the deeper ring back exactly as FloorScopePolicy left it —
        // the dwell paces the STEP, it does not shut the floor.
        assertTrue(BelowFeetPolicy.mineable(true, false, 2, true, true, true));
    }
}
