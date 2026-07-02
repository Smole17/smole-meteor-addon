package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.superminer.SweepAimController.Aim;
import ru.smole.addon.feature.superminer.SweepAimController.Candidate;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
        c.tick(0f, 0f, 25f, 0f, 0f, candidates);
        assertEquals(2L, c.targetId());
    }

    @Test
    void selection_and_glide_are_wrap_aware_across_180() {
        // From yaw 170: candidate at -170 is 20 deg away (short way through
        // 180), candidate at 140 is 30 deg away.
        for (long seed = 0; seed < 8; seed++) {
            SweepAimController c = new SweepAimController(100, 100, new Random(seed));
            List<Candidate> candidates = List.of(
                new Candidate(1L, 140f, 0f),
                new Candidate(2L, -170f, 0f)
            );
            // Speed 10, distance 20 -> the glide takes 3 ticks (minimum).
            Aim aim = c.tick(170f, 0f, 10f, 0f, 0f, candidates);
            assertEquals(2L, c.targetId());
            float progress = SweepAimController.wrapDegrees(aim.yaw() - 170f);
            assertTrue(progress > 0f, "must rotate toward 180, seed " + seed + " went " + progress);
            assertTrue(progress < 25f, "must not overshoot wildly, seed " + seed + " went " + progress);

            for (int i = 0; i < 2; i++) {
                aim = c.tick(aim.yaw(), aim.pitch(), 10f, 0f, 0f, candidates);
            }
            assertEquals(-170f, SweepAimController.wrapDegrees(aim.yaw()), 1e-3);
            assertEquals(0f, aim.pitch(), 1e-3);
        }
    }

    @Test
    void step_is_bounded_and_exact_when_close() {
        assertEquals(25f, SweepAimController.stepAngle(0f, 90f, 25f), 1e-4);
        assertEquals(90f, SweepAimController.stepAngle(80f, 90f, 25f), 1e-4);
        assertEquals(-10f, SweepAimController.stepAngle(0f, -10f, 25f), 1e-4);
    }

    @Test
    void glide_lands_exactly_on_target_within_distance_over_speed_ticks() {
        // 40 deg at 10 deg/tick average -> a 4-tick glide. The bezier path may
        // wander (that's the point), but the landing is exact so vanilla break
        // progress can start accumulating.
        for (long seed = 0; seed < 8; seed++) {
            SweepAimController c = new SweepAimController(100, 100, new Random(seed));
            List<Candidate> one = List.of(new Candidate(7L, 40f, 0f));
            float yaw = 0f, pitch = 0f;
            Aim first = c.tick(yaw, pitch, 10f, 0f, 0f, one);
            assertTrue(SweepAimController.angularDistance(first.yaw(), first.pitch(), 40f, 0f) > 1e-3,
                "seed " + seed + ": must not teleport on the first tick");
            yaw = first.yaw();
            pitch = first.pitch();
            for (int i = 0; i < 3; i++) {
                Aim aim = c.tick(yaw, pitch, 10f, 0f, 0f, one);
                yaw = aim.yaw();
                pitch = aim.pitch();
            }
            assertEquals(7L, c.targetId());
            assertEquals(0f, SweepAimController.angularDistance(yaw, pitch, 40f, 0f), 1e-3,
                "seed " + seed + ": crosshair must rest exactly on the block after 4 ticks");
        }
    }

    @Test
    void glide_follows_target_that_drifts_mid_flight() {
        // The aim point moves 1 deg per tick (player strafing past the block).
        // The glide is re-anchored to the live angles every tick, so the
        // landing tick puts the crosshair on where the block IS, not where it
        // was when the glide started.
        SweepAimController c = controller();
        float yaw = 0f, pitch = 0f;
        for (int call = 1; call <= 4; call++) {
            float targetYaw = 40f + (call - 1);
            Aim aim = c.tick(yaw, pitch, 10f, 0f, 0f, List.of(new Candidate(7L, targetYaw, 0f)));
            yaw = aim.yaw();
            pitch = aim.pitch();
        }
        assertEquals(43f, yaw, 1e-3);
        assertEquals(0f, pitch, 1e-3);
        assertEquals(7L, c.targetId());
    }

    @Test
    void drift_across_180_bends_the_path_instead_of_snapping() {
        // The wrapped end delta flips sign when a target drifts across ±180
        // mid-glide; the unwrapped-continuity tracking must keep the path
        // going forward instead of snapping the head a full circle around.
        for (long seed = 0; seed < 8; seed++) {
            SweepAimController c = new SweepAimController(100, 100, new Random(seed));
            float yaw = 0f, pitch = 0f;
            boolean landed = false;
            for (int call = 1; call <= 16 && !landed; call++) {
                // 179 deg away -> 8-tick glide at speed 25; from call 4 the
                // target has drifted past the ±180 seam to -179.5.
                float targetYaw = call < 4 ? 179f : -179.5f;
                Aim aim = c.tick(yaw, pitch, 25f, 0f, 0f, List.of(new Candidate(7L, targetYaw, 0f)));
                float delta = SweepAimController.wrapDegrees(aim.yaw() - yaw);
                assertTrue(delta > -1f && delta < 75.1f,
                    "seed " + seed + " call " + call + ": tick moved " + delta);
                yaw = aim.yaw();
                pitch = aim.pitch();
                landed = Math.abs(SweepAimController.wrapDegrees(yaw - (-179.5f))) < 0.01f
                    && Math.abs(pitch) < 0.01f;
            }
            assertTrue(landed, "seed " + seed + ": must land on the drifted target");
        }
    }

    @Test
    void rested_target_that_drifts_away_gets_a_new_eased_glide() {
        for (long seed = 0; seed < 8; seed++) {
            SweepAimController c = new SweepAimController(100, 100, new Random(seed));
            List<Candidate> at40 = List.of(new Candidate(7L, 40f, 0f));
            float yaw = 0f, pitch = 0f;
            for (int i = 0; i < 6; i++) {
                Aim aim = c.tick(yaw, pitch, 10f, 0f, 0f, at40);
                yaw = aim.yaw();
                pitch = aim.pitch();
            }
            assertEquals(40f, yaw, 1e-3, "seed " + seed + ": rested on the block");

            // The aim point jumps 40 deg away (player moved): the follow-up
            // must be a fresh eased glide, not a raw fixed step of exactly
            // maxStepDeg toward the target.
            List<Candidate> at80 = List.of(new Candidate(7L, 80f, 0f));
            Aim aim = c.tick(yaw, pitch, 10f, 0f, 0f, at80);
            assertEquals(7L, c.targetId());
            assertTrue(Math.abs(aim.yaw() - 50f) > 1.5f,
                "seed " + seed + ": expected an eased re-glide, got a raw step to " + aim.yaw());
            yaw = aim.yaw();
            pitch = aim.pitch();
            boolean landed = false;
            for (int i = 0; i < 10 && !landed; i++) {
                aim = c.tick(yaw, pitch, 10f, 0f, 0f, at80);
                yaw = aim.yaw();
                pitch = aim.pitch();
                landed = SweepAimController.angularDistance(yaw, pitch, 80f, 0f) <= 1e-3;
            }
            assertTrue(landed, "seed " + seed + ": re-glide must land on the moved block");
        }
    }

    @Test
    void retargets_immediately_and_glides_on_when_target_breaks_mid_flight() {
        SweepAimController c = controller();
        List<Candidate> both = List.of(
            new Candidate(1L, 40f, 0f),
            new Candidate(2L, -60f, 0f)
        );
        float yaw = 0f, pitch = 0f;
        for (int i = 0; i < 2; i++) {
            Aim aim = c.tick(yaw, pitch, 10f, 0f, 0f, both);
            yaw = aim.yaw();
            pitch = aim.pitch();
        }
        assertEquals(1L, c.targetId());

        // Target 1 breaks mid-glide: the very next tick must already be
        // gliding toward target 2 - no idle NO_TARGET gap that would release
        // the attack key.
        List<Candidate> remaining = List.of(new Candidate(2L, -60f, 0f));
        Aim aim = c.tick(yaw, pitch, 10f, 0f, 0f, remaining);
        yaw = aim.yaw();
        pitch = aim.pitch();
        assertEquals(2L, c.targetId());

        boolean landed = false;
        for (int i = 0; i < 20 && !landed; i++) {
            aim = c.tick(yaw, pitch, 10f, 0f, 0f, remaining);
            yaw = aim.yaw();
            pitch = aim.pitch();
            landed = SweepAimController.angularDistance(yaw, pitch, -60f, 0f) <= 1e-3;
        }
        assertTrue(landed, "sweep must flow on and land on the next block");
        assertEquals(2L, c.targetId());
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
        SweepAimController c = new SweepAimController(3, 5, new Random(42));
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
        SweepAimController c = new SweepAimController(3, 100, new Random(42));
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
    void jitter_rides_a_bell_and_is_silent_at_takeoff_and_landing() {
        // Twin runs with the same seed: one with jitter, one without. The
        // difference between them is exactly the applied jitter: it must ramp
        // in from near zero (continuous with the jitter-free rest the glide
        // starts from), peak mid-swing, and be zero on the landing tick.
        SweepAimController withJitter = new SweepAimController(100, 100, new Random(7));
        SweepAimController noJitter = new SweepAimController(100, 100, new Random(7));
        List<Candidate> one = List.of(new Candidate(1L, 60f, 0f));

        float aYaw = 0f, aPitch = 0f, bYaw = 0f, bPitch = 0f;
        float diffFirst = 0f, diffMid = 0f, diffLast = 0f;
        for (int call = 1; call <= 10; call++) { // 60 deg at 6 deg/tick -> 10 ticks
            Aim a = withJitter.tick(aYaw, aPitch, 6f, 5f, 0f, one);
            Aim b = noJitter.tick(bYaw, bPitch, 6f, 0f, 0f, one);
            aYaw = a.yaw();
            aPitch = a.pitch();
            bYaw = b.yaw();
            bPitch = b.pitch();
            float diff = Math.abs(aYaw - bYaw);
            if (call == 1) diffFirst = diff;
            if (call == 5) diffMid = diff;
            if (call == 10) diffLast = diff;
        }
        assertTrue(diffFirst < diffMid, "jitter must ramp in from the takeoff, not snap");
        assertTrue(diffMid > diffLast, "jitter must die toward the landing");
        assertEquals(0f, diffLast, 1e-3);
    }

    @Test
    void jitter_dies_inside_dead_zone_so_aim_rests_on_target() {
        SweepAimController c = controller();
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
    void break_ticks_extend_the_stuck_budget() {
        // failsafe=2, breakTicks=4 -> budget = 2 + (4-1) = 5 dwell ticks.
        // Candidate at 1 deg: the crosshair rests on it from the start.
        SweepAimController c = new SweepAimController(2, 100, new Random(42));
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
        SweepAimController c = new SweepAimController(0, 100, new Random(42));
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
        SweepAimController c = new SweepAimController(0, 100, new Random(42));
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
