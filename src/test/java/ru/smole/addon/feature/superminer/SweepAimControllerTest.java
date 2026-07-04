package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.superminer.SweepAimController.Candidate;
import ru.smole.addon.feature.superminer.SweepAimController.TargetDecision;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SweepAimControllerTest {

    private static SweepAimController controller() {
        return new SweepAimController(100, 100, new Random(42));
    }

    @Test
    void selects_nearest_candidate_by_angle() {
        SweepAimController c = controller();
        List<Candidate> candidates = List.of(
            new Candidate(1L, 60f, 0f),
            new Candidate(2L, 10f, 5f),
            new Candidate(3L, -40f, 0f)
        );
        TargetDecision d = c.tick(0f, 0f, candidates);
        assertEquals(2L, d.targetId());
        assertEquals(2L, c.targetId());
        assertTrue(d.retargeted(), "first selection is a retarget");
    }

    @Test
    void decision_carries_the_target_aim_point() {
        SweepAimController c = controller();
        TargetDecision d = c.tick(0f, 0f, List.of(new Candidate(7L, 40f, -12f)));
        assertEquals(40f, d.yaw(), 1e-4);
        assertEquals(-12f, d.pitch(), 1e-4);
    }

    @Test
    void selection_is_wrap_aware_across_180() {
        // From yaw 170: candidate at -170 is 20 deg away (short way through 180),
        // candidate at 140 is 30 deg away.
        SweepAimController c = controller();
        TargetDecision d = c.tick(170f, 0f, List.of(
            new Candidate(1L, 140f, 0f),
            new Candidate(2L, -170f, 0f)
        ));
        assertEquals(2L, d.targetId());
    }

    @Test
    void retargets_immediately_when_target_breaks() {
        SweepAimController c = controller();
        List<Candidate> both = List.of(new Candidate(1L, 40f, 0f), new Candidate(2L, -60f, 0f));
        c.tick(0f, 0f, both);
        assertEquals(1L, c.targetId());
        // Target 1 gone: the very next tick must already point at 2, no NO_TARGET gap.
        TargetDecision d = c.tick(0f, 0f, List.of(new Candidate(2L, -60f, 0f)));
        assertEquals(2L, d.targetId());
        assertTrue(d.retargeted());
    }

    @Test
    void on_target_flag_tracks_the_dead_zone() {
        SweepAimController c = controller();
        // 1.5 deg away -> inside the 2.5 deg dead zone.
        TargetDecision near = c.tick(0f, 0f, List.of(new Candidate(1L, 1.5f, 0f)));
        assertTrue(near.onTarget());
        // 30 deg away -> outside.
        SweepAimController c2 = controller();
        TargetDecision far = c2.tick(0f, 0f, List.of(new Candidate(1L, 30f, 0f)));
        assertFalse(far.onTarget());
    }

    @Test
    void rested_target_that_drifts_out_of_dead_zone_requests_a_new_glide() {
        SweepAimController c = controller();
        // Land on it (dead zone) first.
        c.tick(0f, 0f, List.of(new Candidate(7L, 1f, 0f)));
        TargetDecision rested = c.tick(1f, 0f, List.of(new Candidate(7L, 1f, 0f)));
        assertTrue(rested.onTarget());
        assertFalse(rested.retargeted(), "no new glide while resting on it");
        // Aim point jumps 40 deg away (player moved) while we were resting.
        TargetDecision drifted = c.tick(1f, 0f, List.of(new Candidate(7L, 41f, 0f)));
        assertEquals(7L, drifted.targetId());
        assertTrue(drifted.retargeted(), "drift out of the dead zone must trigger a fresh glide");
    }

    @Test
    void serpentine_visits_grid_in_nearest_angle_order() {
        SweepAimController c = controller();
        List<Candidate> candidates = new ArrayList<>(List.of(
            new Candidate(1L, -20f, 0f),
            new Candidate(2L, 0f, 0f),
            new Candidate(3L, 20f, 0f),
            new Candidate(4L, 20f, 10f),
            new Candidate(5L, 0f, 10f),
            new Candidate(6L, -20f, 10f)
        ));
        List<Long> visitOrder = new ArrayList<>();
        float yaw = 0f, pitch = 0f;
        for (int i = 0; i < 500 && !candidates.isEmpty(); i++) {
            TargetDecision d = c.tick(yaw, pitch, candidates);
            long id = d.targetId();
            // Simulate the crosshair arriving on the chosen target, then it breaks.
            Candidate t = candidates.stream().filter(x -> x.id() == id).findFirst().orElse(null);
            if (t != null) {
                yaw = t.yaw();
                pitch = t.pitch();
                if (d.onTarget()) {
                    visitOrder.add(id);
                    candidates.remove(t);
                }
            }
        }
        assertEquals(List.of(2L, 5L, 4L, 3L, 1L, 6L), visitOrder);
    }

    @Test
    void stuck_target_is_excluded_then_becomes_eligible_after_ttl() {
        // Candidate at 1 deg is inside the dead zone: every tick counts as dwell.
        // failsafe=3 (breakTicks=1 -> budget 3): selection tick 1 doesn't count,
        // ticks 2-4 dwell (counter 1-3), tick 5 exceeds (counter 4 > 3) -> excluded.
        SweepAimController c = new SweepAimController(3, 5, new Random(42));
        List<Candidate> one = List.of(new Candidate(7L, 1f, 0f));
        for (int i = 0; i < 4; i++) {
            c.tick(1f, 0f, one);
            assertEquals(7L, c.targetId());
        }
        c.tick(1f, 0f, one); // dwell exceeds budget -> excluded
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
        for (int i = 0; i < 4; i++) {
            c.tick(1f, 0f, one);
            assertEquals(SweepAimController.NO_TARGET, c.targetId());
        }
        c.tick(1f, 0f, one); // TTL expired -> selectable again
        assertEquals(7L, c.targetId());
    }

    @Test
    void long_glide_is_not_excluded_by_dwell_budget_but_travel_cap_fires() {
        // Crosshair pinned 150 deg away (never lands): dwell must NOT exclude it;
        // the 100-tick travel cap eventually does.
        SweepAimController c = new SweepAimController(3, 100, new Random(42));
        List<Candidate> one = List.of(new Candidate(7L, 150f, 0f));
        c.tick(0f, 0f, one); // selection
        for (int i = 0; i < 100; i++) {
            c.tick(0f, 0f, one);
            assertEquals(7L, c.targetId(), "still travelling at tick " + (i + 1));
        }
        c.tick(0f, 0f, one); // travel counter exceeds cap
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
    }

    @Test
    void break_ticks_extend_the_stuck_budget() {
        // failsafe=2, breakTicks=4 -> budget = 2 + (4-1) = 5 dwell ticks.
        SweepAimController c = new SweepAimController(2, 100, new Random(42));
        List<Candidate> slow = List.of(new Candidate(7L, 1f, 0f, 0f, 4));
        c.tick(1f, 0f, slow); // selection, counter 0
        for (int i = 0; i < 5; i++) {
            c.tick(1f, 0f, slow);
            assertEquals(7L, c.targetId(), "should survive dwell tick " + (i + 1));
        }
        c.tick(1f, 0f, slow); // counter 6 > 5 -> excluded
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
    }

    @Test
    void cost_bias_makes_quick_block_win_over_closer_slow_block() {
        SweepAimController c = controller();
        List<Candidate> candidates = List.of(
            new Candidate(1L, 10f, 0f, 30f, 60),
            new Candidate(2L, 25f, 0f, 0f, 1)
        );
        c.tick(0f, 0f, candidates);
        assertEquals(2L, c.targetId());
    }

    @Test
    void no_candidates_returns_no_target() {
        SweepAimController c = controller();
        TargetDecision d = c.tick(12f, -3f, List.of());
        assertEquals(SweepAimController.NO_TARGET, d.targetId());
        assertFalse(d.retargeted());
        assertEquals(12f, d.yaw(), 1e-4);
        assertEquals(-3f, d.pitch(), 1e-4);
    }

    @Test
    void reset_clears_target_and_exclusions() {
        SweepAimController c = new SweepAimController(0, 100, new Random(42));
        List<Candidate> one = List.of(new Candidate(9L, 1f, 0f));
        c.tick(1f, 0f, one); // selected
        c.tick(1f, 0f, one); // excluded now (TTL 100)
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
        c.reset();
        c.tick(1f, 0f, one);
        assertEquals(9L, c.targetId());
    }

    @Test
    void exclusion_clears_when_block_leaves_candidates() {
        SweepAimController c = new SweepAimController(0, 100, new Random(42));
        List<Candidate> one = List.of(new Candidate(9L, 1f, 0f));
        c.tick(1f, 0f, one); // selected
        c.tick(1f, 0f, one); // excluded (TTL 100)
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
        c.tick(1f, 0f, List.of()); // block broken -> exclusion pruned
        c.tick(1f, 0f, one);       // regenerated -> selectable immediately
        assertEquals(9L, c.targetId());
    }

    @Test
    void step_is_bounded_and_exact_when_close() {
        assertEquals(25f, SweepAimController.stepAngle(0f, 90f, 25f), 1e-4);
        assertEquals(90f, SweepAimController.stepAngle(80f, 90f, 25f), 1e-4);
        assertEquals(-10f, SweepAimController.stepAngle(0f, -10f, 25f), 1e-4);
    }

    @Test
    void wrapDegrees_matches_convention() {
        assertEquals(-160f, SweepAimController.wrapDegrees(200f), 1e-4);
        assertEquals(160f, SweepAimController.wrapDegrees(-200f), 1e-4);
        assertEquals(-180f, SweepAimController.wrapDegrees(180f), 1e-4);
        assertNotEquals(0f, SweepAimController.angularDistance(170f, 0f, -170f, 0f));
        assertTrue(SweepAimController.angularDistance(170f, 0f, -170f, 0f) < 21f);
    }

    @Test
    void paused_sweep_does_not_exclude_a_rested_target() {
        // Breaking paused (accrueStuck=false): a target rested on well past its
        // dwell budget must stay selected — the sweep must not burn it as stuck.
        SweepAimController c = new SweepAimController(3, 5, new Random(42));
        List<Candidate> one = List.of(new Candidate(7L, 1f, 0f));
        for (int i = 0; i < 20; i++) {
            TargetDecision d = c.tick(1f, 0f, one, false);
            assertEquals(7L, d.targetId(), "rested target survives paused tick " + i);
            assertEquals(7L, c.targetId());
        }
    }

    @Test
    void accrue_stuck_true_matches_the_three_arg_overload() {
        // The 4-arg tick with accrueStuck=true still excludes at tick 5
        // (failsafe=3, breakTicks=1 -> budget 3; counter 4 > 3), same as 3-arg.
        SweepAimController c = new SweepAimController(3, 5, new Random(42));
        List<Candidate> one = List.of(new Candidate(7L, 1f, 0f));
        for (int i = 0; i < 4; i++) {
            c.tick(1f, 0f, one, true);
            assertEquals(7L, c.targetId());
        }
        c.tick(1f, 0f, one, true); // dwell exceeds budget -> excluded
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
    }

    @Test
    void selection_uses_the_committed_reference_not_the_live_look() {
        // A brief WALKING turn dragged the head 180 deg (look=180) toward a walk
        // target behind the mining face, but the committed mining heading is still
        // forward (selRef=0). Selection must stay on the forward block, not snap to
        // the one behind — the fix for "digs a block behind, then turns back".
        SweepAimController c = controller();
        List<Candidate> candidates = List.of(
            new Candidate(1L, 0f, 0f),    // in front of the committed heading
            new Candidate(2L, 180f, 0f)   // directly behind (where the head points)
        );
        TargetDecision d = c.tick(0f, 0f, 180f, 0f, candidates, true);
        assertEquals(1L, d.targetId(), "committed forward reference keeps selection forward");
    }

    @Test
    void behind_block_wins_when_the_live_look_is_the_reference() {
        // Characterizes the pre-fix behaviour the decoupling avoids: when the
        // selection reference IS the walk-turned head (selRef==look==180), the
        // block behind wins and the head snaps to it.
        SweepAimController c = controller();
        List<Candidate> candidates = List.of(
            new Candidate(1L, 0f, 0f),
            new Candidate(2L, 180f, 0f)
        );
        TargetDecision d = c.tick(180f, 0f, 180f, 0f, candidates, true);
        assertEquals(2L, d.targetId());
    }

    @Test
    void on_target_tracks_the_live_look_not_the_selection_reference() {
        // Target is forward (yaw 0). The committed reference is on it (selRef=0) but
        // the actual head is 180 deg away: the crosshair is NOT on the target, so
        // onTarget must reflect the live look, not the selection reference.
        SweepAimController c = controller();
        List<Candidate> one = List.of(new Candidate(7L, 0f, 0f));
        TargetDecision off = c.tick(0f, 0f, 180f, 0f, one, true);
        assertEquals(7L, off.targetId());
        assertFalse(off.onTarget(), "onTarget follows the live look, not the selection reference");
        // Head now resting on the target -> onTarget regardless of the reference.
        SweepAimController c2 = controller();
        TargetDecision on = c2.tick(180f, 0f, 0f, 0f, one, true);
        assertTrue(on.onTarget());
    }
}
