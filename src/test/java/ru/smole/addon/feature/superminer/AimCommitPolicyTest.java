package ru.smole.addon.feature.superminer;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AimCommitPolicyTest {

    private static final double CUBE_HALF = 0.5;
    /** A player head: outline (4,0,4)-(12,8,12), i.e. 0.5 blocks across. */
    private static final double SKULL_HALF = 0.25;

    /** MinerStateMachine.SWEEP_MAX_STROKE_DEG / a tick of sweep-speed 500 (25 deg). */
    private static final int SWEEP_TICKS_PER_BLOCK = 1;

    // ---- the regression this class exists for --------------------------------

    @Test
    void a_full_cube_the_tool_cannot_one_shot_must_be_latched() {
        // The reported bug: a diamond block under a stone pickaxe with Efficiency III is
        // ~36 ticks of work. The sweep advances about one block-width per tick, so the
        // crosshair sits on it for one tick, the pass is declared spent on arrival, the
        // head glides on and vanilla resets destroyProgress. Repeat forever at 0 BPS.
        assertTrue(AimCommitPolicy.commits(CUBE_HALF, 36),
            "a full cube that needs a run of ticks must be held, not crossed");
    }

    @Test
    void one_tick_more_than_the_sweep_gives_it_is_already_enough() {
        // There is no partial credit: vanilla accumulates destroyProgress only while the
        // crosshair stays on the SAME block, so a 2-tick block crossed in 1 tick breaks
        // exactly as often as a 36-tick one does — never.
        assertTrue(AimCommitPolicy.commits(CUBE_HALF, SWEEP_TICKS_PER_BLOCK + 1));
    }

    // ---- the tuned lawnmower must not move -----------------------------------

    @Test
    void a_one_shot_full_cube_is_still_crossed_and_never_latched() {
        // The whole glide-and-cross model, and the mine it was measured on (everything
        // hardness 0.0-0.2, one-shot). This is the assertion that says the ~20 BPS path
        // is untouched.
        assertTrue(AimCommitPolicy.crossable(1));
        assertFalse(AimCommitPolicy.commits(CUBE_HALF, 1));
    }

    @Test
    void an_unknown_break_time_does_not_latch() {
        // breakTicks is 0 when the scanner could make no estimate (breakDelta <= 0) — the
        // breakthrough door builds a candidate straight from the eval without the
        // pool's breakDelta filter. Absence of an estimate is not evidence of slowness,
        // and latching on it would park the head on a block nothing says we can break.
        assertFalse(AimCommitPolicy.commits(CUBE_HALF, 0));
    }

    // ---- the sub-cube rule this generalises ----------------------------------

    @Test
    void a_sub_cube_target_is_latched_whatever_its_break_time() {
        // The original commit, unchanged: a skull is narrower than the sweep's own
        // arrival tolerance, so "arrived" fires while the crosshair is off it. That is a
        // reason to latch independent of how fast the tool goes through it.
        assertTrue(AimCommitPolicy.commits(SKULL_HALF, 1));
        assertTrue(AimCommitPolicy.commits(SKULL_HALF, 20));
    }

    // ---- the pool-level question the sweep pass asks --------------------------

    @Test
    void a_pool_with_nothing_the_tool_one_shots_has_no_crossable_mass() {
        // What the turn-worth floor needs to know. The floor prices a swing against the
        // cheaper pass it could make instead, and when every block in reach has to be
        // stood on and ground through, there is no cheaper pass — refusing them all only
        // stands still. Same shape of exemption as the dead-aim one.
        assertFalse(AimCommitPolicy.anyCrossable(List.of(slow(1), slow(2))));
        assertTrue(AimCommitPolicy.anyCrossable(List.of(slow(1), oneShot(2))));
        assertFalse(AimCommitPolicy.anyCrossable(List.of()),
            "an empty pool offers no cheap pass either");
    }

    private static SweepAimController.Candidate slow(long id) {
        return new SweepAimController.Candidate(id, 0f, 0f, 0f, 36);
    }

    private static SweepAimController.Candidate oneShot(long id) {
        return new SweepAimController.Candidate(id, 0f, 0f);
    }

    @Test
    void the_two_reasons_are_independent() {
        // Size and speed are separate failures of the same model, and either one alone
        // is sufficient — a slab the tool one-shots is too small to arrive at, and a
        // full cube the tool grinds through is too slow to cross.
        assertTrue(AimCommitPolicy.commits(SKULL_HALF, 1));
        assertTrue(AimCommitPolicy.commits(CUBE_HALF, 4));
        assertFalse(AimCommitPolicy.commits(CUBE_HALF, 1));
    }
}
