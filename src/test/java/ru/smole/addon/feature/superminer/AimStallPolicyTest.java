package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The watchdog for a target the module is aiming at and cannot break.
 *
 * <p><b>The hole it fills.</b> {@code SuperMiner}'s unbreakable-block watch is keyed on
 * {@code attacking && crosshairBlock != null}. Both halves fail together on the case that
 * matters: when the crosshair cannot land on the block, {@code BreakDriver#hold} refuses to
 * hold the key, so there is no crosshair block AND no attack — and the watch counts zero.
 * Measured on 2026-08-20: {@code stuck 0/0} in all 1622 windows of the session that produced
 * the ten-second park reported from the seat.
 *
 * <p>So this asks the other question — is the block the module has COMMITTED TO producing
 * anything — and a break is the only thing that resets it. That is the same shape as
 * {@link WalkFutilityPolicy}, one layer in: the walk asks it of the body, this asks it of the
 * aim.
 */
class AimStallPolicyTest {

    @Test
    void a_head_in_flight_is_never_a_stall() {
        // The census measures 6.4 ticks of head travel per block on the turning windows, and a
        // pass endpoint is held across the whole glide. The floor has to clear that by a wide
        // margin or this fires on ordinary sweeping.
        assertFalse(AimStallPolicy.stalled(6, 1));
        assertFalse(AimStallPolicy.stalled(20, 1));
        assertTrue(AimStallPolicy.MIN_STALL_TICKS >= 40);
    }

    @Test
    void a_target_that_produces_nothing_is_written_off() {
        assertTrue(AimStallPolicy.stalled(AimStallPolicy.MIN_STALL_TICKS, 1));
        assertFalse(AimStallPolicy.stalled(AimStallPolicy.MIN_STALL_TICKS - 1, 1));
    }

    @Test
    void a_slow_block_gets_its_own_break_time_and_then_some() {
        // A block the tool genuinely grinds for five seconds must not be cut off at three. The
        // limit scales with the block's OWN expected break time, exactly as the crosshair watch
        // scales its own.
        int slow = 100;                                   // five seconds of honest grinding
        assertFalse(AimStallPolicy.stalled(slow, slow));
        assertTrue(AimStallPolicy.stalled(slow * AimStallPolicy.BREAK_SLACK, slow));
    }

    @Test
    void the_limit_never_falls_below_the_floor_for_a_one_shot_block() {
        assertTrue(AimStallPolicy.limit(0) >= AimStallPolicy.MIN_STALL_TICKS);
        assertTrue(AimStallPolicy.limit(1) >= AimStallPolicy.MIN_STALL_TICKS);
    }

    @Test
    void it_is_far_shorter_than_the_park_it_replaces() {
        // Reported as "неприлично долго... по 10 секунд". Whatever else this is, it has to end
        // sooner than that -- and it must still leave room for a legitimate grind.
        assertTrue(AimStallPolicy.limit(1) <= 100, "must beat the 10-second park by a wide margin");
    }
}
