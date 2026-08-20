package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Whether the body should stop mining and get back on the ground first.
 *
 * <p><b>The measurement this exists for.</b> Vanilla divides mining speed by five unless
 * {@code onGround()} — the last operation of {@code Player.getDestroySpeed} in the 26.2
 * bytecode is {@code invokevirtual onGround:()Z ; ldc 5.0f ; fdiv} — and nothing rescues it,
 * not a ladder and not water. Measured over 218 diag windows with both break apertures on:
 *
 * <pre>
 *   airborne &lt;= 5%    1.036 breaks per mining tick   (= 20.7 BPS)   n=149
 *   airborne 5-30%     0.665                                          n=47
 *   airborne &gt;= 30%   0.432                                          n=22
 * </pre>
 *
 * <p>{@code corr(airborne share, breaks per mining tick) = -0.62} at t=11.5. The module
 * already exceeds its 20 BPS target whenever the body is grounded; the ~10% of mining ticks
 * spent hanging are the entire remaining gap. The bad windows carry {@code jmp 0} and
 * {@code takeoff 0} — a body hanging on one of the mine's ladders, not one in flight.
 *
 * <p><b>Bounded on both sides.</b> A grace period, because a step-hop leaves the ground for a
 * few ticks by design and reacting to that would fight the module's own movement. And a
 * budget, because letting go on a ladder means vanilla sinks the body at 0.15/tick and a deep
 * shaft would swallow it — the earlier unmanaged version of exactly this cost 17 blocks in
 * six seconds. Past the budget the answer goes back to MINE and the strand machinery, which
 * already handles a body below its depth band, takes over.
 */
class GroundingPolicyTest {

    @Test
    void a_grounded_body_always_mines() {
        for (boolean climbable : new boolean[]{false, true}) {
            for (int t : new int[]{0, 5, 500}) {
                assertEquals(GroundingPolicy.Action.MINE,
                    GroundingPolicy.decide(true, climbable, false, t));
            }
        }
    }

    @Test
    void a_deliberate_climb_is_never_interrupted() {
        assertEquals(GroundingPolicy.Action.MINE,
            GroundingPolicy.decide(false, true, true, 100),
            "the ascent governor owns the body while it is carrying it up");
    }

    @Test
    void a_body_in_free_fall_has_no_ladder_to_step_off() {
        assertEquals(GroundingPolicy.Action.MINE,
            GroundingPolicy.decide(false, false, false, 100),
            "falling resolves itself; releasing keys mid-air buys nothing");
    }

    @Test
    void the_first_ticks_off_the_ground_are_a_step_hop_not_a_hang() {
        for (int t = 0; t < GroundingPolicy.GRACE_TICKS; t++) {
            assertEquals(GroundingPolicy.Action.MINE,
                GroundingPolicy.decide(false, true, false, t), "tick " + t);
        }
    }

    @Test
    void hanging_on_a_ladder_past_the_grace_dismounts() {
        assertEquals(GroundingPolicy.Action.DISMOUNT,
            GroundingPolicy.decide(false, true, false, GroundingPolicy.GRACE_TICKS));
    }

    @Test
    void the_dismount_gives_up_rather_than_ride_a_shaft_down() {
        int last = GroundingPolicy.GRACE_TICKS + GroundingPolicy.DISMOUNT_BUDGET_TICKS - 1;
        assertEquals(GroundingPolicy.Action.DISMOUNT,
            GroundingPolicy.decide(false, true, false, last));
        assertEquals(GroundingPolicy.Action.MINE,
            GroundingPolicy.decide(false, true, false, last + 1),
            "past the budget the strand machinery owns the problem, not this");
    }

    @Test
    void the_bounds_are_shorter_than_the_cost_they_are_there_to_avoid() {
        assertTrue(GroundingPolicy.GRACE_TICKS > 0 && GroundingPolicy.GRACE_TICKS <= 10,
            "long enough to ignore a hop, short enough that hanging is caught in under a second");
        // 0.15 blocks a tick while sinking on a climbable: the budget must not spend more
        // than a few blocks of depth, which is what the earlier unmanaged slide did wrong.
        assertTrue(GroundingPolicy.DISMOUNT_BUDGET_TICKS * 0.15 <= 4.0,
            "a budget that can sink more than four blocks is a shaft ride");
    }
}
