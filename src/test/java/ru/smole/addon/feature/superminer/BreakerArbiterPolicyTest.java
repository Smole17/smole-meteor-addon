package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Which breaker owns this tick.
 *
 * <p>Two breakers ran side by side: vanilla's, driven by the attack key against whatever the
 * crosshair rests on, and the named one, driven by position. The named one stood down
 * whenever vanilla was going to take a block — 1091 refusals in 1604 mining ticks — because
 * two breaks in one movement tick is what Grim's MultiBreak keys on.
 *
 * <p>The fix is not to allow the second break. It is to stop running the second breaker: the
 * named path gets first refusal, and anything it declines still falls through to the
 * crosshair, so the arbitration itself costs no ticks.
 */
class BreakerArbiterPolicyTest {

    @Test
    void the_named_break_gets_the_tick_when_it_queued() {
        assertEquals(BreakerArbiterPolicy.Breaker.NAMED,
            BreakerArbiterPolicy.arbitrate(true, true));
    }

    @Test
    void vanilla_takes_what_the_named_path_declined() {
        assertEquals(BreakerArbiterPolicy.Breaker.VANILLA,
            BreakerArbiterPolicy.arbitrate(false, true));
    }

    @Test
    void neither_runs_when_neither_is_eligible() {
        assertEquals(BreakerArbiterPolicy.Breaker.NEITHER,
            BreakerArbiterPolicy.arbitrate(false, false));
    }

    @Test
    void a_queued_named_break_wins_even_where_vanilla_would_not_have_run() {
        // The named path does not need vanilla's permission; it needs vanilla's silence.
        assertEquals(BreakerArbiterPolicy.Breaker.NAMED,
            BreakerArbiterPolicy.arbitrate(true, false));
    }

    @Test
    void the_vanilla_key_is_down_only_when_vanilla_owns_the_tick() {
        assertTrue(BreakerArbiterPolicy.vanillaKeyDown(false, true));
        assertFalse(BreakerArbiterPolicy.vanillaKeyDown(true, true));
        assertFalse(BreakerArbiterPolicy.vanillaKeyDown(true, false));
        assertFalse(BreakerArbiterPolicy.vanillaKeyDown(false, false));
    }

    @Test
    void the_two_breakers_are_never_both_live() {
        for (boolean named : new boolean[] {false, true}) {
            for (boolean vanilla : new boolean[] {false, true}) {
                BreakerArbiterPolicy.Breaker who =
                    BreakerArbiterPolicy.arbitrate(named, vanilla);
                boolean vanillaLive = BreakerArbiterPolicy.vanillaKeyDown(named, vanilla);
                boolean namedLive = who == BreakerArbiterPolicy.Breaker.NAMED;
                assertFalse(vanillaLive && namedLive,
                    "both breakers live for named=" + named + " vanilla=" + vanilla);
            }
        }
    }

    /**
     * The pair the per-tick arbiter above cannot see.
     *
     * <p>The named dig leaves from {@code SendMovementPacketsEvent.Post}, after the tick's
     * flying packet; vanilla's leaves before it. So the window Grim's MultiBreak counts inside
     * holds {@code named(N)} and {@code vanilla(N+1)} — two ticks, one window — and the fix is
     * a one-tick latch, not a wider same-tick test. See {@code DigStreamTest} for the packet
     * stream this produces.
     */
    @Test
    void a_named_break_that_fired_costs_vanilla_the_following_tick() {
        assertFalse(BreakerArbiterPolicy.vanillaMayBreak(true, true));
        assertTrue(BreakerArbiterPolicy.vanillaMayBreak(true, false));
        assertFalse(BreakerArbiterPolicy.vanillaMayBreak(false, false),
            "and it never makes an ineligible tick eligible");
    }

    /**
     * ...and it is the only pair withheld. Consecutive named breaks are separated by a flying
     * packet, so the latch must not stand the NAMED path down after its own fire — that would
     * halve the ceiling to one break every other window.
     */
    @Test
    void the_latch_never_stands_the_named_path_down() {
        boolean vanilla = BreakerArbiterPolicy.vanillaMayBreak(true, true);
        assertEquals(BreakerArbiterPolicy.Breaker.NAMED,
            BreakerArbiterPolicy.arbitrate(true, vanilla));
    }
}
