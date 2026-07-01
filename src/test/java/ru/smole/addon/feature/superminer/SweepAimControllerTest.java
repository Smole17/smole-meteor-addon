package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.superminer.SweepAimController.Aim;
import ru.smole.addon.feature.superminer.SweepAimController.Candidate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SweepAimControllerTest {

    private static SweepAimController controller() {
        return new SweepAimController(100, 100, 15f);
    }

    @Test
    void selects_nearest_candidate_by_angle() {
        SweepAimController c = controller();
        List<Candidate> candidates = List.of(
            new Candidate(1L, 60f, 0f),
            new Candidate(2L, 10f, 5f),
            new Candidate(3L, -40f, 0f)
        );
        c.tick(0f, 0f, 25f, 0f, 0f, candidates);
        assertEquals(2L, c.targetId());
    }

    @Test
    void selection_is_wrap_aware_across_180() {
        SweepAimController c = controller();
        // From yaw 170: candidate at -170 is 20 deg away, candidate at 140 is 30 deg away.
        List<Candidate> candidates = List.of(
            new Candidate(1L, 140f, 0f),
            new Candidate(2L, -170f, 0f)
        );
        Aim aim = c.tick(170f, 0f, 10f, 0f, 0f, candidates);
        assertEquals(2L, c.targetId());
        // Step must go + (toward 180), not -. Ease-out at 20 deg out scales
        // the 10 deg step by 20/40 -> +5.
        assertEquals(175f, aim.yaw(), 1e-4);
    }

    @Test
    void step_is_bounded_and_exact_when_close() {
        assertEquals(25f, SweepAimController.stepAngle(0f, 90f, 25f), 1e-4);
        assertEquals(90f, SweepAimController.stepAngle(80f, 90f, 25f), 1e-4);
        assertEquals(-10f, SweepAimController.stepAngle(0f, -10f, 25f), 1e-4);
    }

    @Test
    void advances_to_next_target_when_current_disappears() {
        SweepAimController c = controller();
        List<Candidate> candidates = new ArrayList<>(List.of(
            new Candidate(1L, 0f, 0f),
            new Candidate(2L, 30f, 0f),
            new Candidate(3L, 60f, 0f)
        ));
        c.tick(0f, 0f, 90f, 0f, 0f, candidates);
        assertEquals(1L, c.targetId());
        candidates.remove(0); // block broken
        c.tick(0f, 0f, 90f, 0f, 0f, candidates);
        assertEquals(2L, c.targetId());
        candidates.remove(0);
        c.tick(30f, 0f, 90f, 0f, 0f, candidates);
        assertEquals(3L, c.targetId());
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
            Aim aim = c.tick(yaw, pitch, 10f, 0f, 0f, candidates);
            yaw = aim.yaw();
            pitch = aim.pitch();
            long id = c.targetId();
            Candidate target = candidates.stream().filter(x -> x.id() == id).findFirst().orElse(null);
            if (target != null
                && SweepAimController.angularDistance(yaw, pitch, target.yaw(), target.pitch()) < 0.01f) {
                visitOrder.add(id); // "broken": crosshair arrived
                candidates.remove(target);
            }
        }
        // Greedy nearest-angle walk from (0,0): 2 (d=0) -> 5 (d=10) -> 4
        // (d=20, ties with 6 but earlier in list) -> 3 (d=10) -> 1 (d=40) -> 6.
        assertEquals(List.of(2L, 5L, 4L, 3L, 1L, 6L), visitOrder);
    }

    @Test
    void stuck_target_is_excluded_then_becomes_eligible_after_ttl() {
        // Candidate at 1 deg is inside the dead zone, so every tick counts as
        // dwell. The selection tick doesn't increment the dwell counter, so
        // with failsafe=3 (breakTicks=1 -> budget 3) the target survives ticks
        // 1-4 and is excluded on tick 5 (counter reaches 4 > 3). TTL 5 is set
        // on tick 5 and decremented at the start of ticks 6-10; it expires
        // during tick 10, making the candidate selectable again that same tick.
        SweepAimController c = new SweepAimController(3, 5, 15f);
        List<Candidate> one = List.of(new Candidate(7L, 1f, 0f));
        for (int i = 0; i < 4; i++) {
            c.tick(0f, 0f, 0.001f, 0f, 0f, one); // resting on target, never breaks
            assertEquals(7L, c.targetId());
        }
        c.tick(0f, 0f, 0.001f, 0f, 0f, one); // dwell exceeds budget -> excluded
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
        for (int i = 0; i < 4; i++) {
            c.tick(0f, 0f, 0.001f, 0f, 0f, one);
            assertEquals(SweepAimController.NO_TARGET, c.targetId());
        }
        c.tick(0f, 0f, 0.001f, 0f, 0f, one); // TTL expired -> selectable again
        assertEquals(7L, c.targetId());
    }

    @Test
    void long_glide_is_not_excluded_by_dwell_budget_but_travel_cap_fires() {
        // Target 150 deg away, crosshair pinned far away (caller never moves):
        // the dwell budget (failsafe 3) must NOT exclude it mid-glide; the
        // 100-tick travel cap eventually does.
        SweepAimController c = new SweepAimController(3, 100, 15f);
        List<Candidate> one = List.of(new Candidate(7L, 150f, 0f));
        c.tick(0f, 0f, 0.001f, 0f, 0f, one); // selection tick
        for (int i = 0; i < 100; i++) {
            c.tick(0f, 0f, 0.001f, 0f, 0f, one);
            assertEquals(7L, c.targetId(), "still gliding at travel tick " + (i + 1));
        }
        c.tick(0f, 0f, 0.001f, 0f, 0f, one); // travel counter exceeds cap
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
    }

    @Test
    void jitter_is_attenuated_near_target_and_full_far_away() {
        SweepAimController c = new SweepAimController(100, 100, 15f);
        // 5 deg from target: attenuation = (5-2.5)/(15-2.5) = 0.2; the eased
        // step (90 * 0.25 = 22.5) still clamps onto the target (yaw 5).
        Aim near = c.tick(0f, 0f, 90f, 3f, 0f, List.of(new Candidate(1L, 5f, 0f)));
        assertEquals(5f + 3f * 0.2f, near.yaw(), 1e-4);

        SweepAimController c2 = new SweepAimController(100, 100, 15f);
        // 90 deg away: attenuation clamps to 1, ease factor is 1.
        Aim far = c2.tick(0f, 0f, 10f, 3f, 0f, List.of(new Candidate(1L, 90f, 0f)));
        assertEquals(10f + 3f, far.yaw(), 1e-4);
    }

    @Test
    void jitter_dies_inside_dead_zone_so_aim_rests_on_target() {
        SweepAimController c = new SweepAimController(100, 100, 15f);
        // 1.5 deg from target is inside the 2.5 deg dead zone: the crosshair
        // snaps to the aim point and jitter is fully suppressed.
        Aim aim = c.tick(0f, 0f, 90f, 10f, 10f, List.of(new Candidate(1L, 1.5f, 0f)));
        assertEquals(1.5f, aim.yaw(), 1e-4);
        assertEquals(0f, aim.pitch(), 1e-4);

        // And it stays put on subsequent ticks (no feedback wobble).
        Aim next = c.tick(aim.yaw(), aim.pitch(), 90f, 10f, -10f, List.of(new Candidate(1L, 1.5f, 0f)));
        assertEquals(1.5f, next.yaw(), 1e-4);
        assertEquals(0f, next.pitch(), 1e-4);
    }

    @Test
    void step_eases_out_near_target_but_keeps_minimum_speed() {
        SweepAimController c = new SweepAimController(100, 100, 15f);
        // 20 deg out with maxStep 25: ease = 20/40 -> step 12.5.
        Aim aim = c.tick(0f, 0f, 25f, 0f, 0f, List.of(new Candidate(1L, 20f, 0f)));
        assertEquals(12.5f, aim.yaw(), 1e-4);

        SweepAimController c2 = new SweepAimController(100, 100, 15f);
        // 8 deg out: raw ease 8/40 = 0.2 clamps to the 0.25 floor -> step 6.25.
        Aim aim2 = c2.tick(0f, 0f, 25f, 0f, 0f, List.of(new Candidate(1L, 8f, 0f)));
        assertEquals(6.25f, aim2.yaw(), 1e-4);
    }

    @Test
    void break_ticks_extend_the_stuck_budget() {
        // failsafe=2, breakTicks=4 -> budget = 2 + (4-1) = 5 dwell ticks.
        // Candidate at 1 deg: the crosshair rests on it from the start.
        SweepAimController c = new SweepAimController(2, 100, 15f);
        List<Candidate> slow = List.of(new Candidate(7L, 1f, 0f, 0f, 4));
        c.tick(0f, 0f, 0.001f, 0f, 0f, slow); // selection tick, counter 0
        for (int i = 0; i < 5; i++) {
            c.tick(0f, 0f, 0.001f, 0f, 0f, slow);
            assertEquals(7L, c.targetId(), "should survive dwell tick " + (i + 1));
        }
        c.tick(0f, 0f, 0.001f, 0f, 0f, slow); // counter 6 > 5 -> excluded
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
    }

    @Test
    void cost_bias_makes_quick_block_win_over_closer_slow_block() {
        SweepAimController c = controller();
        // Slow block 10 deg away with +30 bias loses to quick block 25 deg away.
        List<Candidate> candidates = List.of(
            new Candidate(1L, 10f, 0f, 30f, 60),
            new Candidate(2L, 25f, 0f, 0f, 1)
        );
        c.tick(0f, 0f, 25f, 0f, 0f, candidates);
        assertEquals(2L, c.targetId());
    }

    @Test
    void no_candidates_returns_current_aim_and_no_target() {
        SweepAimController c = controller();
        Aim aim = c.tick(12f, -3f, 25f, 5f, 5f, List.of());
        assertEquals(12f, aim.yaw(), 1e-4);
        assertEquals(-3f, aim.pitch(), 1e-4);
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
    }

    @Test
    void reset_clears_target_and_exclusions() {
        // failsafe=0 + candidate in the dead zone: the first dwell tick after
        // selection excludes.
        SweepAimController c = new SweepAimController(0, 100, 15f);
        List<Candidate> one = List.of(new Candidate(9L, 1f, 0f));
        c.tick(0f, 0f, 0.001f, 0f, 0f, one); // selected
        c.tick(0f, 0f, 0.001f, 0f, 0f, one); // excluded now (TTL 100)
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
        c.reset();
        c.tick(0f, 0f, 0.001f, 0f, 0f, one);
        assertEquals(9L, c.targetId());
    }

    @Test
    void exclusion_clears_when_block_leaves_candidates() {
        // failsafe=0 + candidate in the dead zone: the first dwell tick after
        // selection excludes.
        SweepAimController c = new SweepAimController(0, 100, 15f);
        List<Candidate> one = List.of(new Candidate(9L, 1f, 0f));
        c.tick(0f, 0f, 0.001f, 0f, 0f, one); // selected
        c.tick(0f, 0f, 0.001f, 0f, 0f, one); // excluded (TTL 100)
        assertEquals(SweepAimController.NO_TARGET, c.targetId());
        c.tick(0f, 0f, 0.001f, 0f, 0f, List.of()); // block broken -> exclusion pruned
        c.tick(0f, 0f, 0.001f, 0f, 0f, one); // block regenerated -> selectable immediately
        assertEquals(9L, c.targetId());
    }

    @Test
    void wrapDegrees_matches_convention() {
        assertEquals(-160f, SweepAimController.wrapDegrees(200f), 1e-4);
        assertEquals(160f, SweepAimController.wrapDegrees(-200f), 1e-4);
        assertEquals(-180f, SweepAimController.wrapDegrees(180f), 1e-4);
        assertNotEquals(0f, SweepAimController.angularDistance(170f, 0f, -170f, 0f));
        assertTrue(SweepAimController.angularDistance(170f, 0f, -170f, 0f) < 21f);
    }
}
