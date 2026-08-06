package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static ru.smole.addon.feature.superminer.AscentRoutePolicy.RouteOutcome.COOLED;
import static ru.smole.addon.feature.superminer.AscentRoutePolicy.RouteOutcome.UNCARVABLE;
import static ru.smole.addon.feature.superminer.AscentRoutePolicy.RouteOutcome.VIABLE;

/**
 * The route arbitration extracted out of {@code AscentGovernor}'s route loop after a review
 * found its {@code cool}/{@code arm} guard unreachable: with a single-slot cooldown, at most
 * one of the four candidates could ever be reported {@code COOLED}, so the
 * {@code anyCooled && !anyRejected} guard that produced {@code cool} could never be true. Every
 * case here is a case that in-loop shape could not be put in front of a test at all.
 */
class AscentRoutePolicyTest {

    // ------------------------------------------------------------------------ bestRoute

    @Test
    void a_free_route_beats_a_three_break_route_whichever_position_it_is_tried_in() {
        // Nothing can beat free: a step already standing with three clear cells over it costs
        // no breaks at all, whichever slot in the search order it occupies.
        assertEquals(0, AscentRoutePolicy.bestRoute(
            new AscentRoutePolicy.RouteOutcome[] {VIABLE, VIABLE},
            new int[] {0, 3}));
        assertEquals(1, AscentRoutePolicy.bestRoute(
            new AscentRoutePolicy.RouteOutcome[] {VIABLE, VIABLE},
            new int[] {3, 0}));
    }

    @Test
    void a_tie_keeps_the_earliest_candidate() {
        // Strictly-cheaper wins, so equal-cost routes resolve to whichever the body already
        // faces — the earliest entry in the caller's order.
        assertEquals(0, AscentRoutePolicy.bestRoute(
            new AscentRoutePolicy.RouteOutcome[] {VIABLE, VIABLE, VIABLE, VIABLE},
            new int[] {1, 1, 1, 1}));
    }

    @Test
    void no_viable_route_returns_negative_one() {
        assertEquals(-1, AscentRoutePolicy.bestRoute(
            new AscentRoutePolicy.RouteOutcome[] {COOLED, UNCARVABLE, COOLED, UNCARVABLE},
            new int[] {0, 0, 0, 0}));
    }

    // ------------------------------------------------------------------------ routeRefusal

    @Test
    void all_four_cooled_gives_cool() {
        assertEquals(AscentStepPolicy.COOL, AscentRoutePolicy.routeRefusal(
            new AscentRoutePolicy.RouteOutcome[] {COOLED, COOLED, COOLED, COOLED}));
    }

    @Test
    void one_cooled_plus_three_uncarvable_does_not_give_cool() {
        // Finding 1, pinned so it cannot regress. With the old single-slot cooldown, at most
        // one candidate could ever be COOLED — so this exact shape (one genuinely cooled, the
        // other three genuinely tried and rejected) is the case that proved `cool` could never
        // print: `anyCooled` was true and `anyRejected` was also true, so the guard failed and
        // `arm` rendered every time instead. The moment even one candidate was actually probed
        // and rejected, this must return null so the caller leaves armedTick standing and the
        // token renders `arm` — a real carvability failure must not be masked by an unrelated
        // column's cooldown.
        assertNull(AscentRoutePolicy.routeRefusal(
            new AscentRoutePolicy.RouteOutcome[] {COOLED, UNCARVABLE, UNCARVABLE, UNCARVABLE}));
    }

    @Test
    void all_four_uncarvable_gives_no_word() {
        // Nothing was skipped by a cooldown at all — every candidate was tried and genuinely
        // failed, so `arm` is the honest word and this method has nothing to add.
        assertNull(AscentRoutePolicy.routeRefusal(
            new AscentRoutePolicy.RouteOutcome[] {UNCARVABLE, UNCARVABLE, UNCARVABLE, UNCARVABLE}));
    }
}
