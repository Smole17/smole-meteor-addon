package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The ceiling the SERVER puts on breaking, which is lower than the client's.
 *
 * <p>Not an anticheat inference: the plugin is Smole's own and the check is
 * {@code org.kolbasa3.anticheat.AntiNuker} in the sibling {@code prison-normal} repo.
 * It counts {@code BlockBreakEvent} per player into a map, clears that map on a
 * {@code runTaskTimer(..., 0L, 40L)}, and reports anyone over {@code BREAK_LIMIT = 55}:
 *
 * <pre>
 *   int breaks = nuker.getOrDefault(uuid, 0) + 1;
 *   if (breaks &gt; BREAK_LIMIT) { nuker.remove(uuid); report(p); }
 * </pre>
 *
 * <p>55 blocks per 40 ticks is 27.5 BPS, which one break a tick could never reach — but two
 * a tick is 40 BPS and would trip it inside the first window. So the moment the named break
 * is allowed to share a tick with vanilla's, this becomes the binding constraint rather than
 * a theoretical one.
 *
 * <p><b>Why a trailing window bounds a tumbling one.</b> The plugin's window is a fixed
 * two-second bucket on the server's own scheduler and the client cannot know its phase. It
 * does not need to: every tumbling 40-tick bucket is contained in some trailing 40-tick
 * window, so holding the trailing maximum under the limit holds every bucket under it too,
 * whatever the alignment.
 */
class BreakRateLimiterTest {

    @Test
    void the_budget_leaves_headroom_under_the_servers_own_limit() {
        assertTrue(BreakRateLimiter.BUDGET < BreakRateLimiter.SERVER_LIMIT,
            "a budget at the limit is a report on the first tie");
        assertEquals(40, BreakRateLimiter.WINDOW_TICKS, "AntiNuker's runTaskTimer period");
        assertEquals(55, BreakRateLimiter.SERVER_LIMIT, "AntiNuker's BREAK_LIMIT");
    }

    @Test
    void an_empty_history_allows_a_break() {
        assertTrue(new BreakRateLimiter().allowed(0L));
    }

    @Test
    void breaks_inside_the_window_accumulate_until_the_budget_is_spent() {
        BreakRateLimiter limiter = new BreakRateLimiter();
        int last = BreakRateLimiter.WINDOW_TICKS - 1;
        for (int i = 0; i < BreakRateLimiter.BUDGET; i++) {
            int tick = i % BreakRateLimiter.WINDOW_TICKS;   // all of it inside ONE window
            assertTrue(limiter.allowed(tick), "break " + i + " is still within budget");
            limiter.record(tick);
        }
        assertFalse(limiter.allowed(last),
            "the budget is spent and the window has not moved on");
    }

    /**
     * The budget spread wider than the window never exhausts it, because the early breaks
     * have left the trailing window before the late ones arrive. That is the whole point of
     * a rate limit rather than a counter, and it is also the shape of ordinary mining: 50
     * breaks over 50 ticks is 20 BPS, which is the one-a-tick ceiling and must never be
     * refused.
     */
    @Test
    void a_budget_spread_wider_than_the_window_is_never_refused() {
        BreakRateLimiter limiter = new BreakRateLimiter();
        for (int tick = 0; tick < 200; tick++) {
            assertTrue(limiter.allowed(tick), "one break a tick is 20 BPS and always legal");
            limiter.record(tick);
        }
    }

    @Test
    void the_window_slides_so_old_breaks_stop_counting() {
        BreakRateLimiter limiter = new BreakRateLimiter();
        for (int i = 0; i < BreakRateLimiter.BUDGET; i++) limiter.record(0L);
        assertFalse(limiter.allowed(BreakRateLimiter.WINDOW_TICKS - 1));
        // one full window after that break, it is out of the trailing window
        assertTrue(limiter.allowed(BreakRateLimiter.WINDOW_TICKS),
            "a break 40 ticks old is outside the trailing window");
    }

    @Test
    void several_breaks_in_one_tick_all_count() {
        BreakRateLimiter limiter = new BreakRateLimiter();
        for (int i = 0; i < BreakRateLimiter.BUDGET; i++) limiter.record(7L);
        assertFalse(limiter.allowed(7L), "the whole budget was spent inside a single tick");
        assertFalse(limiter.allowed(7L + BreakRateLimiter.WINDOW_TICKS - 1));
        assertTrue(limiter.allowed(7L + BreakRateLimiter.WINDOW_TICKS));
    }

    @Test
    void a_jump_forward_clears_everything_it_passes() {
        BreakRateLimiter limiter = new BreakRateLimiter();
        for (int i = 0; i < BreakRateLimiter.BUDGET; i++) limiter.record(i);
        // A long pause — idle, walking, a mine reset. Nothing may be left behind to count.
        assertTrue(limiter.allowed(100_000L));
        limiter.record(100_000L);
        assertTrue(limiter.allowed(100_000L), "one break does not exhaust a fresh window");
    }

    @Test
    void the_trailing_maximum_never_exceeds_the_budget() {
        // The property the class exists for, exercised the way the miner drives it: offer a
        // break every tick for far longer than one window and count what any 40 ticks hold.
        BreakRateLimiter limiter = new BreakRateLimiter();
        int[] perTick = new int[400];
        for (int t = 0; t < 400; t++) {
            for (int attempt = 0; attempt < 2; attempt++) {   // two a tick, as multi-break does
                if (limiter.allowed(t)) {
                    limiter.record(t);
                    perTick[t]++;
                }
            }
        }
        for (int start = 0; start + BreakRateLimiter.WINDOW_TICKS <= 400; start++) {
            int sum = 0;
            for (int t = start; t < start + BreakRateLimiter.WINDOW_TICKS; t++) sum += perTick[t];
            assertTrue(sum <= BreakRateLimiter.SERVER_LIMIT,
                "window at " + start + " held " + sum + ", over AntiNuker's limit");
        }
    }

    /**
     * The precondition the guarantee above rests on, and the one that shipped broken.
     *
     * <p>A budget is only a bound if EVERY producer asks before spending it. The named break
     * asked; vanilla's crosshair break did not, because it happens by itself whenever the
     * attack key is down. Measured live on 2026-08-20 with {@code multi-break} on: a peak of
     * 55 breaks in a rolling two seconds against {@code AntiNuker}'s limit of 55, and windows
     * reading 33.8 BPS against the 27.5 that limit allows — the named path stood down at the
     * budget and vanilla carried on past it.
     *
     * <p>This test does not assert a fix. It asserts the shape of the failure, so that the
     * class carries the reason both the packet and the attack key have to be gated.
     */
    @Test
    void a_producer_that_does_not_ask_defeats_the_budget() {
        BreakRateLimiter limiter = new BreakRateLimiter();
        int[] perTick = new int[BreakRateLimiter.WINDOW_TICKS];
        for (int t = 0; t < BreakRateLimiter.WINDOW_TICKS; t++) {
            if (limiter.allowed(t)) {          // the named break: gated
                limiter.record(t);
                perTick[t]++;
            }
            limiter.record(t);                 // vanilla: reports, never asks
            perTick[t]++;
        }
        int sum = 0;
        for (int n : perTick) sum += n;
        assertTrue(sum > BreakRateLimiter.SERVER_LIMIT,
            "an ungated producer must be shown to break the bound, or the bound reads as safe");
    }
}
