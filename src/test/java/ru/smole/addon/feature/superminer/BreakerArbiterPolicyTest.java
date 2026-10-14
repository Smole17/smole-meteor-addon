package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What keeps the two breakers out of one movement window.
 *
 * <p>Two breakers run side by side: vanilla's, driven by the attack key against whatever the
 * crosshair rests on, and the named one, driven by position. They are separated by the FLYING
 * packet, not by the client tick — vanilla's dig for tick N lands in the window behind it and
 * the named dig for tick N in the window ahead — so the pair that shares a window is
 * {@code named(N)} with {@code vanilla(N+1)}, and a one-tick latch is the whole guard.
 *
 * <p>This class used to hold a same-tick arbiter as well, which released vanilla's key
 * whenever a named break was QUEUED. It was written against a per-tick window model that
 * {@link BreakerArbiterPolicy#vanillaMayBreak} later corrected and it was never revisited.
 * It cost near seven dead mining ticks a second; see {@code DigStreamTest}.
 */
class BreakerArbiterPolicyTest {

    @Test
    void the_key_follows_vanillas_own_eligibility_and_nothing_else() {
        assertTrue(BreakerArbiterPolicy.vanillaKeyDown(true));
        assertFalse(BreakerArbiterPolicy.vanillaKeyDown(false));
    }

    /**
     * The pair the per-tick arbiter could not see.
     *
     * <p>The named dig leaves from {@code SendMovementPacketsEvent.Post}, after the tick's
     * flying packet; vanilla's leaves before it. So the window Grim's MultiBreak counts inside
     * holds {@code named(N)} and {@code vanilla(N+1)} — two ticks, one window — and the fix is
     * a one-tick latch, not a wider same-tick test.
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
     * packet, so nothing here stands the NAMED path down after its own fire — that would halve
     * the ceiling to one break every other window.
     *
     * <p>The latch takes vanilla's tick and never the named path's: there is no term in this
     * class a named break can be refused by.
     */
    @Test
    void the_latch_constrains_vanilla_only() {
        assertFalse(BreakerArbiterPolicy.vanillaMayBreak(true, true));
        // Nothing above reads a queued or a fired named break as a reason to withhold the
        // NEXT named break, and nothing reads a queued one as a reason to release the key.
        assertTrue(BreakerArbiterPolicy.vanillaKeyDown(
            BreakerArbiterPolicy.vanillaMayBreak(true, false)));
    }
}
