package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The module forbade DIGGING a pit deeper than one step beside itself and then walked into
 * one it did not dig.
 *
 * <p>Reported 2026-08-22 on a mine holding two small masses, one riddled with holes and one
 * solid: the miner took the nearer holey one, broke a couple of blocks, fell deep and could
 * not mine afterwards. Three of its own steering paths costed a drop at zero — the creep's
 * one-cell floor probe (consulted only while the dwell held), the four-block-ahead wall probe
 * whose comment asserted that a wanted block ahead "means solid mass (not a hole)", and the
 * direct-reposition corridor check that tested passability and never footing.
 *
 * <p>These tests pin the two things that could break it again: that an ordinary step down
 * stays free — refusing those is the most expensive thing ever measured here ({@code ledge 19
 * fwd 0% -> 14 BPS}) — and that the bound is A*'s own, so the routed and the steered paths
 * cannot drift apart again.
 */
class WalkDropPolicyTest {

    // ------------------------------------------------------------------ the walk gate

    @Test
    void solid_footing_is_never_charged_for() {
        // The overwhelmingly common case, and the one this must cost nothing on: the creep
        // pressing into a face across intact ground.
        assertTrue(WalkDropPolicy.mayEnter(0));
    }

    @Test
    void an_ordinary_step_down_stays_free() {
        // This is the whole reason the bound is not ClimbPolicy.MAX_CLIMB. A body that
        // refuses to drop a block is not being careful, it is broken in a new direction —
        // and it was measured at a third of the throughput. See StepDownPolicy round 1.
        assertTrue(WalkDropPolicy.mayEnter(1));
        assertTrue(WalkDropPolicy.mayEnter(2));
    }

    @Test
    void the_bound_is_the_pathfinders_own_fall_height() {
        // A* has always costed falls at three and verified a landing. The defect was that
        // two of the three movement paths never asked its question at all, so the last
        // depth it permits must be the last depth the creep permits.
        assertTrue(WalkDropPolicy.mayEnter(WalkDropPolicy.MAX_WALK_DROP));
        assertFalse(WalkDropPolicy.mayEnter(WalkDropPolicy.MAX_WALK_DROP + 1));
        assertEquals(3, WalkDropPolicy.MAX_WALK_DROP);
    }

    @Test
    void a_shaft_is_refused_and_so_is_anything_deeper_than_the_probe_looks() {
        // The probe saturates rather than counting to the bottom of the mine, so a
        // saturated reading has to refuse exactly as a true depth would.
        assertFalse(WalkDropPolicy.mayEnter(WalkDropPolicy.PROBE_DEPTH));
        assertFalse(WalkDropPolicy.mayEnter(64));
    }

    @Test
    void the_probe_looks_exactly_one_layer_past_the_bound() {
        // One lookup per layer, and nothing above the bound needs distinguishing: a
        // four-block hole and a shaft to bedrock are the same refusal.
        assertEquals(WalkDropPolicy.MAX_WALK_DROP + 1, WalkDropPolicy.PROBE_DEPTH);
    }

    // ------------------------------------------------------------------ the target term

    @Test
    void a_stance_on_intact_ground_is_not_docked() {
        assertEquals(0.0, WalkDropPolicy.penalty(0, 8));
    }

    @Test
    void a_stance_over_nothing_but_holes_is_worth_no_more_than_empty_ground() {
        // Tied to the whole of the density term, exactly as WalkReachPolicy is: "this mass
        // counts for nothing" without ever saying "this place does not exist". A hard
        // refusal here has a reverted precedent in this codebase.
        assertEquals(WalkTargetPolicy.CLUSTER_CAP, WalkDropPolicy.penalty(8, 8));
    }

    @Test
    void the_docking_scales_with_how_holey_the_stance_is() {
        // Half the columns open is half the docking — so a mass with one hole in it still
        // beats an equally distant mass that is mostly void, and neither is excluded.
        double half = WalkDropPolicy.penalty(4, 8);
        assertEquals(WalkTargetPolicy.CLUSTER_CAP / 2.0, half);
        assertTrue(half > WalkDropPolicy.penalty(1, 8));
        assertTrue(half < WalkDropPolicy.penalty(7, 8));
    }

    @Test
    void a_missing_probe_disables_the_term_rather_than_dividing_by_zero() {
        // The shortlist probe needs a stand spot to sit in; when there is none,
        // WalkReachPolicy's own docking is the answer and this one says nothing.
        assertEquals(0.0, WalkDropPolicy.penalty(0, 0));
        assertEquals(0.0, WalkDropPolicy.penalty(3, 0));
    }

    @Test
    void the_docking_never_runs_away_on_a_miscounted_probe() {
        // Defensive: the caller counts columns and probes them in the same loop, but a
        // future caller that does not must not be able to make one mass infinitely bad.
        assertEquals(WalkTargetPolicy.CLUSTER_CAP, WalkDropPolicy.penalty(99, 8));
    }
}
