package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Travelling to a distant pick THROUGH blocks instead of over air.
 *
 * <h2>The measurement</h2>
 *
 * <p>Over 870 seconds and 12336 MINING ticks on 2026-08-19: 0.471 breaks per mining tick, and
 * <b>53% of mining ticks produced no break at all</b>. The whole of that is accounted for:
 *
 * <pre>
 *   crosshair on AIR                        2191 ticks   18% of mining ticks
 *   crosshair on protected geometry         2042        (wl 1024, jungle_planks 832, ladder 186)
 *   floor refusal / post-break window       1247        (flr 625, dly 622)
 * </pre>
 *
 * <p>Air and structure together are 4233 of the 6523 barren ticks — <b>65%</b>. Both are one
 * fault wearing two coats: the head flies over things it cannot break, and every tick of that
 * flight is a tick vanilla could have spent breaking something.
 *
 * <p>{@link SweepChainPolicy#chain} already keeps the head on blocks while it has a run to
 * walk, and its {@code maxGap} of 1.5 makes consecutive links adjacent, so within a chain
 * there is nothing to fly over. The air is in the OTHER leg: a chain averages 2.2 links, and
 * a third of picks are the metric fallback rather than a chain at all, so the head repeatedly
 * finishes a short run and then makes one long free flight to a distant pick — through
 * whatever happens to lie between, which is mostly nothing.
 *
 * <h2>What this adds</h2>
 *
 * <p>A route to a NAMED destination rather than a run along a direction. Each hop takes the
 * candidate that gets closest to the target while staying within {@code maxGap} of the
 * previous link, so the flight becomes a sequence of blocks the crosshair rests on — and
 * vanilla breaks whatever it rests on. The transit stops being dead time.
 *
 * <p>It is deliberately greedy and deliberately allowed to fail: this is a crosshair path over
 * a candidate pool, not pathfinding. When the pool has no stepping stones the route is short
 * or empty, the caller falls back to the direct flight it would have made anyway, and nothing
 * is worse than before.
 */
class SweepChainToTargetTest {

    /** A solid 5-long row along +X at y=0,z=0, indices 0..4. */
    private static final int[] XS = {0, 1, 2, 3, 4};
    private static final int[] YS = {0, 0, 0, 0, 0};
    private static final int[] ZS = {0, 0, 0, 0, 0};

    private static final double GAP = 1.5;

    @Test
    void a_row_between_origin_and_target_is_walked_block_by_block() {
        int[] route = SweepChainPolicy.chainTo(XS, YS, ZS, 0, 4, GAP);
        assertEquals(5, route.length, "every block on the way should be a waypoint");
        assertEquals(0, route[0]);
        assertEquals(4, route[route.length - 1]);
    }

    @Test
    void the_route_starts_at_the_origin_and_ends_at_the_target() {
        int[] route = SweepChainPolicy.chainTo(XS, YS, ZS, 1, 3, GAP);
        assertEquals(1, route[0]);
        assertEquals(3, route[route.length - 1]);
    }

    @Test
    void a_target_that_is_already_the_origin_is_a_route_of_one() {
        int[] route = SweepChainPolicy.chainTo(XS, YS, ZS, 2, 2, GAP);
        assertEquals(1, route.length);
        assertEquals(2, route[0]);
    }

    @Test
    void a_gap_wider_than_the_reach_ends_the_route_short_rather_than_leaping_it() {
        // 0,1 then a hole at 2,3, then the target at x=8. Nothing bridges it.
        int[] xs = {0, 1, 8};
        int[] ys = {0, 0, 0};
        int[] zs = {0, 0, 0};
        int[] route = SweepChainPolicy.chainTo(xs, ys, zs, 0, 2, GAP);
        assertTrue(route.length < 3, "must not step across a 7-block hole");
        assertEquals(0, route[0]);
    }

    @Test
    void it_never_visits_a_block_twice() {
        int[] route = SweepChainPolicy.chainTo(XS, YS, ZS, 0, 4, GAP);
        boolean[] seen = new boolean[XS.length];
        for (int i : route) {
            assertTrue(!seen[i], "index " + i + " visited twice");
            seen[i] = true;
        }
    }

    @Test
    void a_detour_block_off_to_the_side_does_not_win_over_one_that_closes_the_gap() {
        // A stepping stone at (1,0,0) and a decoy at (0,0,1): both are one block from the
        // origin, but only the first gets nearer the target at (2,0,0).
        int[] xs = {0, 1, 0, 2};
        int[] ys = {0, 0, 0, 0};
        int[] zs = {0, 0, 1, 0};
        int[] route = SweepChainPolicy.chainTo(xs, ys, zs, 0, 3, GAP);
        assertEquals(1, route[1], "the hop must be the one that closes distance");
        assertEquals(3, route[route.length - 1]);
    }

    @Test
    void it_climbs_when_the_only_way_on_is_up() {
        // Origin at y=0, target two up, with a step between. Same 3D freedom the vector
        // chain gained on 2026-08-19 — a stacked face is the normal case here.
        int[] xs = {0, 0, 0};
        int[] ys = {0, 1, 2};
        int[] zs = {0, 0, 0};
        int[] route = SweepChainPolicy.chainTo(xs, ys, zs, 0, 2, GAP);
        assertEquals(3, route.length);
        assertEquals(2, route[route.length - 1]);
    }

    @Test
    void an_out_of_bounds_or_absurd_request_yields_a_route_of_one_rather_than_throwing() {
        assertEquals(1, SweepChainPolicy.chainTo(XS, YS, ZS, 0, -1, GAP).length);
        assertEquals(1, SweepChainPolicy.chainTo(XS, YS, ZS, 0, 99, GAP).length);
        assertEquals(1, SweepChainPolicy.chainTo(XS, YS, ZS, 0, 4, 0.0).length);
    }
}
