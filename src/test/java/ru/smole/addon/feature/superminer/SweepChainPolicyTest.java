package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The direction the sweep travels, and the run of blocks it takes in one go.
 *
 * <p>Sweep picks ONE endpoint and glides the crosshair to it. That is a target, not a
 * direction: {@code SweepPassPolicy} scores every fresh pick by harvest-per-degree over
 * the whole frozen sector, so whichever side still has mass wins, and once the near edge
 * of the sector is eaten the winner is always back the way the head came. The head
 * lawnmowers inside a fixed cone, re-crossing air it has already cleared, which is the
 * "ходит туда-сюда по сектору" report.
 *
 * <p>This class supplies what the pick was missing — a committed step in BLOCKS, and the
 * run of blocks that lie along it from a given origin. Two patterns, both cardinal:
 *
 * <ul>
 *   <li>{@code Linear} steps along the cardinal the head faces, i.e. away from the player
 *       and into the mass — driving a corridor.</li>
 *   <li>{@code Horizontal} steps across it, along the row at the same level — shaving a
 *       face. Which of the two perpendiculars is taken is the sweep's committed side.</li>
 * </ul>
 *
 * <p>Cardinal rather than free-angle on purpose: the chain has to name actual blocks, and
 * a mine is a lattice. The yaw-to-cardinal arithmetic mirrors vanilla's
 * {@code Direction.fromYRot} without importing it, so this stays testable without
 * Minecraft on the classpath.
 */
class SweepChainPolicyTest {

    // Vanilla's 2D direction order: 0 south (+Z), 1 west (-X), 2 north (-Z), 3 east (+X).
    private static final SweepChainPolicy.Step SOUTH = new SweepChainPolicy.Step(0, 1);
    private static final SweepChainPolicy.Step WEST = new SweepChainPolicy.Step(-1, 0);
    private static final SweepChainPolicy.Step NORTH = new SweepChainPolicy.Step(0, -1);
    private static final SweepChainPolicy.Step EAST = new SweepChainPolicy.Step(1, 0);

    /** A pool of blocks, in the coordinate-array form the policy reads. */
    private static final class Pool {
        final List<int[]> blocks = new ArrayList<>();

        Pool at(int x, int y, int z) {
            blocks.add(new int[]{x, y, z});
            return this;
        }

        /** As {@link #at}, but the block takes {@code breakTicks} ticks to break. */
        Pool slow(int x, int y, int z, int breakTicks) {
            blocks.add(new int[]{x, y, z, breakTicks});
            return this;
        }

        int[] xs() { return blocks.stream().mapToInt(b -> b[0]).toArray(); }
        int[] ys() { return blocks.stream().mapToInt(b -> b[1]).toArray(); }
        int[] zs() { return blocks.stream().mapToInt(b -> b[2]).toArray(); }

        /** One tick each unless {@link #slow} said otherwise — the one-shot mine. */
        int[] breakTicks() {
            return blocks.stream().mapToInt(b -> b.length > 3 ? b[3] : 1).toArray();
        }

        int[] chain(int origin, SweepChainPolicy.Step step, double maxGap) {
            return SweepChainPolicy.chain(xs(), ys(), zs(), origin, step, maxGap);
        }

        /** The production call: the run may only link blocks the glide takes in passing. */
        int[] chainCrossable(int origin, SweepChainPolicy.Step step, double maxGap) {
            return SweepChainPolicy.chain(xs(), ys(), zs(), breakTicks(), origin, step, maxGap);
        }
    }

    // === The step =========================================================

    @Test
    void linear_steps_along_the_cardinal_the_head_faces() {
        assertEquals(SOUTH, SweepChainPolicy.step(SweepPattern.Linear, 0f, 1));
        assertEquals(WEST, SweepChainPolicy.step(SweepPattern.Linear, 90f, 1));
        assertEquals(NORTH, SweepChainPolicy.step(SweepPattern.Linear, 180f, 1));
        assertEquals(EAST, SweepChainPolicy.step(SweepPattern.Linear, 270f, 1));
    }

    @Test
    void linear_rounds_an_off_angle_to_the_nearest_cardinal() {
        assertEquals(SOUTH, SweepChainPolicy.step(SweepPattern.Linear, 30f, 1));
        assertEquals(WEST, SweepChainPolicy.step(SweepPattern.Linear, 60f, 1));
    }

    @Test
    void the_step_is_the_same_on_both_sides_of_the_yaw_seam() {
        // Yaw is never reduced mod 360 (see AimModulo360Test), so the head arrives here
        // at 179, at -179 and at 541 for the same heading. All three must step north.
        assertEquals(NORTH, SweepChainPolicy.step(SweepPattern.Linear, 179f, 1));
        assertEquals(NORTH, SweepChainPolicy.step(SweepPattern.Linear, -179f, 1));
        assertEquals(NORTH, SweepChainPolicy.step(SweepPattern.Linear, 541f, 1));
    }

    @Test
    void linear_ignores_the_committed_side() {
        // Driving a corridor has only one forward. The side is Horizontal's business.
        assertEquals(SOUTH, SweepChainPolicy.step(SweepPattern.Linear, 0f, 1));
        assertEquals(SOUTH, SweepChainPolicy.step(SweepPattern.Linear, 0f, -1));
    }

    @Test
    void horizontal_steps_across_the_facing_cardinal() {
        // Facing south, the row runs east-west; which way is the committed side.
        assertEquals(WEST, SweepChainPolicy.step(SweepPattern.Horizontal, 0f, 1));
        assertEquals(EAST, SweepChainPolicy.step(SweepPattern.Horizontal, 0f, -1));
    }

    @Test
    void horizontal_stays_perpendicular_at_every_heading() {
        assertEquals(NORTH, SweepChainPolicy.step(SweepPattern.Horizontal, 90f, 1));
        assertEquals(SOUTH, SweepChainPolicy.step(SweepPattern.Horizontal, 90f, -1));
    }

    // === The chain ========================================================

    @Test
    void the_chain_walks_block_by_block_along_the_step() {
        int[] chain = new Pool()
            .at(0, 64, 0)
            .at(0, 64, 1)
            .at(0, 64, 2)
            .at(0, 64, 3)
            .chain(0, SOUTH, 1.5);

        assertArrayEquals(new int[]{0, 1, 2, 3}, chain);
    }

    @Test
    void the_chain_runs_only_forward_from_the_origin() {
        // The block behind the origin is a block the sweep has already crossed. Taking it
        // is the reversal this whole class exists to stop.
        int[] chain = new Pool()
            .at(0, 64, 0)     // 0: behind
            .at(0, 64, 1)     // 1: origin
            .at(0, 64, 2)     // 2: ahead
            .chain(1, SOUTH, 1.5);

        assertArrayEquals(new int[]{1, 2}, chain);
    }

    @Test
    void a_gap_wider_than_the_limit_ends_the_chain() {
        // chain-distance is the reach of one link, not the length of the run: a hole in
        // the face means the next block is a fresh pick, not a link.
        int[] chain = new Pool()
            .at(0, 64, 0)
            .at(0, 64, 1)
            .at(0, 64, 3)     // two blocks on, past a 1.5 limit
            .chain(0, SOUTH, 1.5);

        assertArrayEquals(new int[]{0, 1}, chain);
    }

    @Test
    void a_wider_limit_bridges_the_same_gap() {
        int[] chain = new Pool()
            .at(0, 64, 0)
            .at(0, 64, 1)
            .at(0, 64, 3)
            .chain(0, SOUTH, 2.5);

        assertArrayEquals(new int[]{0, 1, 2}, chain);
    }

    @Test
    void the_chain_follows_a_stepped_face_within_the_limit() {
        // A face that rises a block as it runs: the diagonal link is 1.41, inside 1.5, so
        // the chain climbs it rather than stopping at the step.
        int[] chain = new Pool()
            .at(0, 64, 0)
            .at(0, 65, 1)
            .chain(0, SOUTH, 1.5);

        assertArrayEquals(new int[]{0, 1}, chain);
    }

    @Test
    void a_block_on_the_vector_outranks_a_nearer_one_beside_it() {
        // Both are legal links. The one the head is already travelling toward is the one
        // that costs no extra turn, which is the whole point of committing to a vector.
        int[] chain = new Pool()
            .at(0, 64, 0)     // 0: origin
            .at(1, 64, 0)     // 1: beside, distance 1.0 but perpendicular
            .at(0, 64, 1)     // 2: dead on the step
            .chain(0, SOUTH, 1.5);

        assertEquals(2, chain[1]);
    }

    @Test
    void an_origin_with_nothing_ahead_is_a_chain_of_one() {
        int[] chain = new Pool()
            .at(0, 64, 0)
            .at(5, 64, 9)
            .chain(0, SOUTH, 1.5);

        assertArrayEquals(new int[]{0}, chain);
    }

    // === Vertical links ===================================================
    //
    // The step is horizontal, and until 2026-08-19 so was every link: a candidate was
    // refused unless it made STRICTLY positive progress along the cardinal, so a block
    // directly above the previous one read as "abreast" and ended the chain. Measured on
    // the live mine: the chain was asked 1078 times over 1972 mining ticks and answered
    // 194, and 623 of the 884 refusals — 70% — were exactly this. The face is stacked, not
    // flat (the break census sits at `dy 0/5/12/0`, most of the mass one block up), so a
    // purely horizontal run frequently does not exist.
    //
    // Forward is still the invariant. It is now measured from the ORIGIN and required not
    // to DECREASE, rather than measured per link and required to increase — which keeps
    // every reversal refused while letting the chain climb.

    @Test
    void a_block_straight_above_continues_a_chain_that_has_nowhere_flat_to_go() {
        int[] chain = new Pool()
            .at(0, 64, 0)     // 0: origin
            .at(0, 65, 0)     // 1: straight up — no horizontal progress at all
            .chain(0, SOUTH, 1.5);

        assertArrayEquals(new int[]{0, 1}, chain);
    }

    @Test
    void a_column_is_walked_upward() {
        int[] chain = new Pool()
            .at(0, 64, 0)
            .at(0, 65, 0)
            .at(0, 66, 0)
            .chain(0, SOUTH, 1.5);

        assertArrayEquals(new int[]{0, 1, 2}, chain);
    }

    @Test
    void a_block_on_the_vector_still_outranks_one_straight_above() {
        // A vertical link is a fallback, never a preference: the block the head is already
        // travelling toward costs no extra turn.
        int[] chain = new Pool()
            .at(0, 64, 0)     // 0: origin
            .at(0, 65, 0)     // 1: straight up
            .at(0, 64, 1)     // 2: dead on the step
            .chain(0, SOUTH, 1.5);

        assertEquals(2, chain[1]);
    }

    @Test
    void a_block_beside_the_origin_at_the_same_level_is_taken() {
        // The "abreast" rule is gone, and this is the measurement that removed it: over 143
        // windows the chain was asked 1721 times and answered 510 (30%), with `side` refusing
        // 298 links — and 52% of windows then spent 97.7 degrees of head travel PER BLOCK at
        // 0.297 breaks a mining tick, against 0.897 in the windows that swept. A player working
        // a face moves ACROSS it; the wander the rule feared is the choice of PASS, not a link
        // inside a run already committed to, and `used` already forbids revisiting within one.
        int[] chain = new Pool()
            .at(0, 64, 0)
            .at(1, 64, 0)     // perpendicular to SOUTH, same level
            .chain(0, SOUTH, 1.5);

        assertArrayEquals(new int[]{0, 1}, chain);
    }

    @Test
    void a_block_on_the_step_still_outranks_one_beside_it() {
        // Sideways is admitted, not preferred: the tie-break is distance from where the step
        // points, so a link that buys ground still wins whenever one exists.
        int[] chain = new Pool()
            .at(0, 64, 0)
            .at(1, 64, 0)     // beside
            .at(0, 64, 1)     // on the step (SOUTH is +Z)
            .chain(0, SOUTH, 1.5);

        assertEquals(2, chain[1]);
    }

    @Test
    void a_vertical_link_may_not_be_used_to_reach_back_behind_the_origin() {
        int[] chain = new Pool()
            .at(0, 64, 1)     // 0: origin
            .at(0, 64, 0)     // 1: behind
            .at(0, 65, 0)     // 2: behind AND up — the hop a per-link rule would allow
            .chain(0, SOUTH, 1.5);

        assertArrayEquals(new int[]{0}, chain);
    }

    @Test
    void advance_is_measured_from_the_origin_so_a_climb_does_not_reset_it() {
        // After climbing, ground already covered stays covered: the block at z=0 is level
        // with the head but one step BACK along the run, and must stay refused.
        int[] chain = new Pool()
            .at(0, 64, 0)     // 0: origin,        advance 0
            .at(0, 64, 1)     // 1: forward,       advance 1
            .at(0, 65, 1)     // 2: climb,         advance 1
            .at(0, 65, 0)     // 3: level, but advance 0 — behind where the chain has got to
            .chain(0, SOUTH, 1.5);

        assertArrayEquals(new int[]{0, 1, 2}, chain);
    }

    @Test
    void a_vertical_link_still_obeys_the_gap_limit() {
        int[] chain = new Pool()
            .at(0, 64, 0)
            .at(0, 66, 0)     // two levels up: distance 2.0, outside 1.5
            .chain(0, SOUTH, 1.5);

        assertArrayEquals(new int[]{0}, chain);
    }

    @Test
    void the_chain_never_revisits_a_block() {
        // A ring of blocks around the origin must not walk the chain in a circle back
        // onto itself; every index appears at most once.
        int[] chain = new Pool()
            .at(0, 64, 0).at(0, 64, 1).at(1, 64, 1).at(1, 64, 0)
            .at(1, 64, -1).at(0, 64, -1).at(-1, 64, -1).at(-1, 64, 0).at(-1, 64, 1)
            .chain(0, SOUTH, 1.5);

        for (int i = 0; i < chain.length; i++) {
            for (int j = i + 1; j < chain.length; j++) {
                assertEquals(false, chain[i] == chain[j],
                    "index " + chain[i] + " appears twice in the chain");
            }
        }
    }

    // === Crossability =====================================================
    //
    // The chain IS the glide-and-cross model made explicit: it names a run of blocks and
    // hands the whole polyline to the head, on the premise that vanilla takes each one
    // down in the tick the crosshair is on it. That premise is `AimCommitPolicy.crossable`
    // and the chain never asked it — the run was pure geometry.
    //
    // On a face the tool does not one-shot the cost is not a missed block, it is every
    // block: vanilla accumulates destroyProgress only while the crosshair stays on the
    // SAME block, so a polyline across four grind blocks pays one tick into each and
    // throws all four away, forever. Reported from the seat as sweep "делает вид что их
    // ваншотает и активно двигает мышкой" with `no-grind` off, and answered by switching
    // to Hold — which aims at one block and rests on it, which is what a multi-tick break
    // needs.
    //
    // So a slow block is not a link. It is still mined: with no run to fly the endpoint
    // goes back to SweepPassPolicy.pick, whose harvest already counts only crossable
    // corridor blocks and therefore takes the NEAREST block on a slow face, and the aim
    // commit holds it until it breaks. Nothing special-cases "slow" in either place.

    @Test
    void a_block_the_tool_cannot_one_shot_is_not_a_link() {
        int[] chain = new Pool()
            .at(0, 64, 0)             // 0: origin
            .at(0, 64, 1)             // 1: one-shot
            .slow(0, 64, 2, 12)       // 2: twelve ticks — the glide cannot take it in passing
            .at(0, 64, 3)             // 3: one-shot, but two blocks on from link 1
            .chainCrossable(0, SOUTH, 1.5);

        assertArrayEquals(new int[]{0, 1}, chain);
    }

    @Test
    void a_wide_enough_link_steps_over_the_slow_block_rather_than_onto_it() {
        // The slow block does not end the run, it is simply not a place to rest: at a
        // chain-distance that spans the hole it leaves behind, the run carries on.
        int[] chain = new Pool()
            .at(0, 64, 0)
            .at(0, 64, 1)
            .slow(0, 64, 2, 12)
            .at(0, 64, 3)
            .chainCrossable(0, SOUTH, 2.5);

        assertArrayEquals(new int[]{0, 1, 3}, chain);
    }

    @Test
    void a_face_of_nothing_but_slow_blocks_produces_no_run() {
        // A chain of one is "no run" to the caller, which hands the endpoint back to the
        // tuned pass metric — the nearest-first, latch-until-it-breaks path.
        int[] chain = new Pool()
            .at(0, 64, 0)
            .slow(0, 64, 1, 12)
            .slow(0, 64, 2, 12)
            .slow(0, 64, 3, 12)
            .chainCrossable(0, SOUTH, 1.5);

        assertArrayEquals(new int[]{0}, chain);
    }

    @Test
    void a_one_shot_mine_chains_exactly_as_it_did() {
        // The whole tuned lawnmower is this call on a mine where every block is crossable.
        // It must be the pre-existing run to the last index.
        Pool pool = new Pool()
            .at(0, 64, 0)
            .at(0, 64, 1)
            .at(0, 64, 2)
            .at(0, 64, 3);

        assertArrayEquals(pool.chain(0, SOUTH, 1.5), pool.chainCrossable(0, SOUTH, 1.5));
    }

    @Test
    void a_two_tick_block_is_already_too_slow_to_cross() {
        // ONE_SHOT_TICKS is one because sweep-speed advances about one block-width per
        // tick. Two ticks is a block the crosshair has already left when the second is
        // owed, and the second visit starts from zero exactly like the first.
        int[] chain = new Pool()
            .at(0, 64, 0)
            .slow(0, 64, 1, 2)
            .chainCrossable(0, SOUTH, 1.5);

        assertArrayEquals(new int[]{0}, chain);
    }

    @Test
    void no_break_times_at_all_leaves_every_block_crossable() {
        // The back-compat overload: a caller with no estimate must get the geometry-only
        // run, never an empty one. Absence of an estimate is not evidence of slowness.
        int[] chain = SweepChainPolicy.chain(
            new int[]{0, 0}, new int[]{64, 64}, new int[]{0, 1}, null, 0, SOUTH, 1.5);

        assertArrayEquals(new int[]{0, 1}, chain);
    }
}
