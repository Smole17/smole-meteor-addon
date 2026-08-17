package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The runaway-depth regression and the two rounds it took to place the brake.
 *
 * <p>Round 0, reported 2026-08-04: {@code depth 10/5 c100%} with {@code dw100%} — both
 * vertical brakes reading fully engaged for a whole second while the body lost a layer per
 * second anyway. The brakes govern BREAKING the block under the feet; nothing governed
 * WALKING off the ledge that {@link FloorScopePolicy}'s ring exemption digs.
 *
 * <p>Round 1 gated the body on the depth cap. The cap holds indefinitely past its limit, so
 * the miner was barred from stepping down at all and "became afraid to step down, working
 * around it every way it could".
 *
 * <p>Round 2 gated the body on the dwell instead — correct pace, and it cost the throughput:
 * {@code ledge 19 fwd 0% -> 14 BPS} against {@code ledge 0 fwd 100% -> 20 BPS}. Holding the
 * body is what breaks 20 BPS, because the creep is what feeds the face.
 *
 * <p>So the pace moved off the body and onto the floor: do not dig the hole the body would
 * have to stop at. That is {@link StepDownPolicy#mayMineFooting}; the body-side gate survives
 * only as a backstop for drops the miner did not dig.
 */
class StepDownPolicyTest {

    // ------------------------------------------------------------------ the floor rule

    @Test
    void the_path_under_the_body_is_not_dug_while_the_layer_is_unfinished() {
        // The whole fix, in one assertion: no hole, so no stop, so no lost throughput —
        // and the descent still waits for the dwell.
        assertFalse(StepDownPolicy.mayMineFooting(true, true));
    }

    @Test
    void the_path_opens_the_moment_the_dwell_lifts() {
        // The dwell lifts on its clock OR the instant the layer is spent within reach
        // (LayerDwellPolicy#held). Then taking the floor and stepping down IS the work.
        assertTrue(StepDownPolicy.mayMineFooting(true, false));
    }

    @Test
    void everything_off_the_path_stays_open() {
        // The rest of the low ring is untouched, dwell or no dwell. Deleting it is what
        // bored the 1x2 corridor, and this fix must not quietly re-delete a slice of it.
        assertTrue(StepDownPolicy.mayMineFooting(false, true));
        assertTrue(StepDownPolicy.mayMineFooting(false, false));
    }

    // ------------------------------------------------------------------ the path cone

    @Test
    void dead_ahead_is_in_the_path_and_dead_behind_is_not() {
        assertTrue(StepDownPolicy.inPath(3.0, 3.0));      // straight along the heading
        assertFalse(StepDownPolicy.inPath(-3.0, 3.0));    // straight behind
    }

    @Test
    void the_cone_is_wide_enough_for_a_head_that_roams_the_sweep_sector() {
        // The body creeps along the LIVE head, which roams the whole sector, so a cone
        // narrower than that sector protects the wrong cells and the backstop fires.
        double justInside = Math.cos(Math.toRadians(StepDownPolicy.PATH_CONE_DEG - 1));
        double justOutside = Math.cos(Math.toRadians(StepDownPolicy.PATH_CONE_DEG + 1));
        assertTrue(StepDownPolicy.inPath(justInside, 1.0));
        assertFalse(StepDownPolicy.inPath(justOutside, 1.0));
        assertTrue(StepDownPolicy.PATH_CONE_DEG >= 45.0, "narrower than the sweep sector");
    }

    @Test
    void the_players_own_column_is_not_this_rule_to_answer() {
        // Zero horizontal offset: that is the sinking column, governed by FloorScopePolicy
        // and the three brakes behind it. Answering here would double-govern it, and a
        // divide by zero would answer NaN.
        assertFalse(StepDownPolicy.inPath(0.0, 0.0));
    }

    // ------------------------------------------------------------------ the backstop

    @Test
    void solid_footing_ahead_is_never_refused() {
        // The overwhelmingly common case: the creep eats into a face across untouched
        // ground. Nothing here may cost a tick of it — `fwd%` tracks BPS almost exactly.
        assertTrue(StepDownPolicy.mayAdvance(true, true));
        assertTrue(StepDownPolicy.mayAdvance(true, false));
    }

    @Test
    void a_drop_the_miner_did_not_dig_still_waits_for_the_dwell() {
        assertFalse(StepDownPolicy.mayAdvance(false, true));
        assertTrue(StepDownPolicy.mayAdvance(false, false));
    }

    @Test
    void the_probe_reaches_past_the_body_but_not_past_the_next_cell() {
        // The body half-width is 0.3 and it only starts falling once its trailing edge
        // clears the cell it stands in, so a probe shorter than the half-width would
        // sample the cell the body is already in and never see the pit. Longer than a
        // block and it refuses the creep over ground two cells away that the body will
        // never reach in this pass.
        assertTrue(StepDownPolicy.PROBE_AHEAD > 0.3);
        assertTrue(StepDownPolicy.PROBE_AHEAD < 1.0);
    }
}
