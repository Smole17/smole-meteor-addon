package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DigDownPolicyTest {

    // Near-mass gate for range 4.5: max(2.5, 4.5*0.6) = 2.7, squared = 7.29.
    private static final double NEAR_GATE_SQ = 2.7 * 2.7;

    @Test
    void no_walk_target_allows_digging_down() {
        assertTrue(DigDownPolicy.allowed(64, false, 0, 0.0, NEAR_GATE_SQ));
    }

    @Test
    void walk_target_below_feet_allows_digging_down() {
        // Layer descent / standing on top of a flat mass: the remaining work is
        // itself below, so the floor underfoot is the mass.
        assertTrue(DigDownPolicy.allowed(64, true, 60, 100.0, NEAR_GATE_SQ));
    }

    @Test
    void near_at_or_above_walk_target_forbids_digging_down() {
        // An adjacent upper mass is about to be worked: don't pit yourself
        // below it (top-down guarantee).
        assertFalse(DigDownPolicy.allowed(64, true, 66, 4.0, NEAR_GATE_SQ));
    }

    @Test
    void far_elevated_walk_target_still_allows_digging_down() {
        // The bug: a distant, denser terrace scores as the walk target and sits
        // above the feet, but being far away it cannot strand the player. The
        // abundant floor underfoot must stay minable instead of the miner
        // walking off across a flat field and stalling.
        assertTrue(DigDownPolicy.allowed(64, true, 70, 144.0, NEAR_GATE_SQ));
    }

    @Test
    void near_same_level_walk_target_forbids_digging_down() {
        assertFalse(DigDownPolicy.allowed(64, true, 64, 4.0, NEAR_GATE_SQ));
    }

    // --- walkMassHolds: the reported «пойти и вскопать блоки по бокам» half.
    // The near gate above is ~2.7 blocks, so a real face five blocks to the side has
    // never vetoed the floor — and once descendNow() holds (which it does as soon as
    // the reach thins), floorAllowed grants the floor through `descendNow` anyway.
    // This is the veto that lets the operator say how far the miner will walk before
    // it takes the ground out from under itself.

    private static final double HOLD_SQ = 8.0 * 8.0; // walk-before-descend = 8

    @Test
    void walk_hold_is_off_at_radius_zero() {
        // 0 = knob off: nothing about today's behaviour moves, whatever the target.
        assertFalse(DigDownPolicy.walkMassHolds(true, true, 64, 64, 4.0, 0.0));
        assertFalse(DigDownPolicy.walkMassHolds(true, true, 64, 70, 25.0, 0.0));
    }

    @Test
    void a_real_mass_at_or_above_the_feet_within_the_radius_holds_the_floor() {
        // The reported case: a face five blocks to the side, at feet level.
        assertTrue(DigDownPolicy.walkMassHolds(true, true, 64, 64, 25.0, HOLD_SQ));
        assertTrue(DigDownPolicy.walkMassHolds(true, true, 64, 66, 25.0, HOLD_SQ));
        assertTrue(DigDownPolicy.walkMassHolds(true, true, 64, 64, HOLD_SQ, HOLD_SQ)); // exactly at the bound
    }

    @Test
    void a_mass_beyond_the_radius_does_not_hold_the_floor() {
        // Past the radius the operator has said "not worth the trek" — the floor
        // underfoot is the work, which is the flat-field case `allowed` protects.
        assertFalse(DigDownPolicy.walkMassHolds(true, true, 64, 64, 144.0, HOLD_SQ));
    }

    @Test
    void a_mass_below_the_feet_never_holds_the_floor() {
        // Mass below is not a reason to refuse descending — it is the reason to descend.
        assertFalse(DigDownPolicy.walkMassHolds(true, true, 64, 60, 25.0, HOLD_SQ));
    }

    @Test
    void a_lone_straggler_never_holds_the_floor() {
        // Viability is WalkTargetPolicy's straggler floor. Abandoning the floor to trek
        // after one crumb is the slow, robotic behaviour this whole area fights
        // (SweepAbandonPolicy) — the veto exists for a real face, not for a leftover.
        assertFalse(DigDownPolicy.walkMassHolds(true, false, 64, 64, 25.0, HOLD_SQ));
    }

    @Test
    void no_walk_target_never_holds_the_floor() {
        assertFalse(DigDownPolicy.walkMassHolds(false, true, 64, 64, 0.0, HOLD_SQ));
    }
}
