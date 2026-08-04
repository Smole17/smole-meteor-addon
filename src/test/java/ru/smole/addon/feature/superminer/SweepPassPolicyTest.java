package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.superminer.SweepAimController.Candidate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SweepPassPolicyTest {

    /** Same cap the miner uses (SuperMiner.SWEEP_MAX_STROKE_DEG). */
    private static final float CAP = 50f;

    private static Candidate at(float yaw) {
        return new Candidate((long) yaw, yaw, 0f);
    }

    /** A candidate off the horizon, for the corridor/pitch cases. Ids stay unique
     *  because the yaw and pitch are combined. */
    private static Candidate at(float yaw, float pitch) {
        return new Candidate((long) (yaw * 1000f + pitch), yaw, pitch);
    }

    private static Candidate byId(List<Candidate> pool, long id) {
        for (Candidate c : pool) if (c.id() == id) return c;
        throw new AssertionError("picked id not in pool: " + id);
    }

    @Test
    void stroke_continues_in_the_committed_direction() {
        // The reported spin, in one decision: the head is mid-pass to the RIGHT and
        // a block sits 20° further right, but a farther one sits 70° BEHIND to the
        // left. "Farthest from the head" (the old rule) picks the left one and whips
        // the head across the face; a pass must carry on the way it was going.
        List<Candidate> pool = List.of(at(20f), at(-70f));

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(pool, 0f, 0f, 1, CAP);

        assertNotNull(p);
        assertEquals(20f, byId(pool, p.id()).yaw());
        assertEquals(1, p.direction());
    }

    @Test
    void stroke_takes_the_farthest_block_in_that_direction_within_the_cap() {
        // Within the committed side the lawnmower is unchanged — aim FAR and glide
        // the crosshair through the nearer blocks — but never past the stroke cap.
        // It survives the switch to value scoring because the far endpoint is the one
        // whose glide line crosses every block between: that is WHY aiming far pays.
        List<Candidate> pool = List.of(at(10f), at(25f), at(45f), at(80f));

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(pool, 0f, 0f, 1, CAP);

        assertEquals(45f, byId(pool, p.id()).yaw());
    }

    @Test
    void a_lone_far_block_loses_to_a_lone_near_one() {
        // The reported "goes for the farther block". Neither endpoint harvests anything
        // on the way, so the far one is simply three times the travel for the same one
        // block. The old rule maximised the angle and took it every time.
        List<Candidate> pool = List.of(at(5f), at(45f));

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(pool, 0f, 0f, 1, CAP);

        assertEquals(5f, byId(pool, p.id()).yaw());
    }

    @Test
    void a_short_turn_the_other_way_beats_a_long_one_the_committed_way() {
        // The other half of the same report — "it could have turned 90 left and instead
        // went right the long way round". Direction commitment is a nudge through
        // near-ties, not a licence to cross the whole sector for nothing.
        List<Candidate> pool = List.of(at(-4f), at(45f));

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(pool, 0f, 0f, 1, CAP);

        assertEquals(-4f, byId(pool, p.id()).yaw());
        assertEquals(-1, p.direction(), "and the sweep commits to the side it actually turned to");
    }

    @Test
    void a_dense_face_still_beats_a_stray_next_to_the_crosshair() {
        // ...and the nudge must not go the other way either: a real face is worth
        // crossing the sector for, which is the whole ~20 BPS lawnmower.
        List<Candidate> pool = new ArrayList<>();
        pool.add(at(-3f));                                  // a stray, right by the head
        for (float y = 10f; y <= 45f; y += 5f) pool.add(at(y)); // a face

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(pool, 0f, 0f, 1, CAP);

        assertEquals(45f, byId(pool, p.id()).yaw());
    }

    @Test
    void blocks_off_the_glide_line_are_not_counted_as_harvested() {
        // The harvest is what the crosshair actually crosses. A block at the same yaw
        // but 30 degrees below the line is not on the way, and pretending it is would
        // reproduce the old "glides across air to a far endpoint".
        List<Candidate> online = List.of(at(45f, 0f), at(20f, 0f));
        List<Candidate> offline = List.of(at(45f, 0f), at(20f, -30f));

        assertEquals(2, SweepPassPolicy.harvest(online, 0f, 0f, online.get(0)));
        assertEquals(1, SweepPassPolicy.harvest(offline, 0f, 0f, offline.get(0)));
    }

    @Test
    void a_block_past_the_endpoint_is_not_harvested_by_that_pass() {
        // Only what lies BETWEEN the head and the endpoint is broken on the way.
        List<Candidate> pool = List.of(at(20f), at(45f));
        assertEquals(1, SweepPassPolicy.harvest(pool, 0f, 0f, byId(pool, 20L)));
        assertEquals(2, SweepPassPolicy.harvest(pool, 0f, 0f, byId(pool, 45L)));
    }

    @Test
    void a_block_behind_the_head_is_not_harvested_by_a_forward_pass() {
        List<Candidate> pool = List.of(at(45f), at(-20f));
        assertEquals(1, SweepPassPolicy.harvest(pool, 0f, 0f, byId(pool, 45L)));
    }

    @Test
    void an_endpoint_the_head_already_rests_on_harvests_only_itself() {
        List<Candidate> pool = List.of(at(0f), at(20f));
        assertEquals(1, SweepPassPolicy.harvest(pool, 0f, 0f, byId(pool, 0L)));
    }

    @Test
    void a_preferred_block_counts_double_toward_a_harvest() {
        List<Candidate> pool = List.of(at(20f), at(10f));
        assertEquals(2f, SweepPassPolicy.harvest(pool, 0f, 0f, byId(pool, 20L)));
        assertEquals(4f, SweepPassPolicy.harvest(pool, 0f, 0f, byId(pool, 20L),
            (SweepPassPolicy.Weigher) id -> SweepPassPolicy.PREFERRED_WEIGHT));
        assertEquals(3f, SweepPassPolicy.harvest(pool, 0f, 0f, byId(pool, 20L),
            (SweepPassPolicy.Weigher) id -> id == 10L ? SweepPassPolicy.PREFERRED_WEIGHT : 1f));
    }

    @Test
    void a_preference_steers_the_pass_without_hiding_the_alternative() {
        // Passage-first as a weight: a run of preferred (body-level) blocks wins over an
        // equally long run of ordinary ones, which is the corridor-first intent...
        List<Candidate> pool = new ArrayList<>();
        for (float y = 5f; y <= 30f; y += 5f) pool.add(at(y));    // ids 5..30, "body level"
        for (float y = -5f; y >= -30f; y -= 5f) pool.add(at(y));  // ids -5..-30

        SweepPassPolicy.Pass preferRight =
            SweepPassPolicy.pick(pool, 0f, 0f, -1, CAP,
                (SweepPassPolicy.Weigher) id -> id > 0 ? SweepPassPolicy.PREFERRED_WEIGHT : 1f);
        assertTrue(byId(pool, preferRight.id()).yaw() > 0f,
            "the preferred side wins even against the committed direction");

        // ...but the preference is not a filter: with nothing worth mowing on the
        // preferred side, a block on the other side is still perfectly selectable.
        List<Candidate> thin = List.of(at(40f), at(-5f), at(-10f), at(-15f));
        SweepPassPolicy.Pass p = SweepPassPolicy.pick(thin, 0f, 0f, 1, CAP,
            (SweepPassPolicy.Weigher) id -> id == 40L ? SweepPassPolicy.PREFERRED_WEIGHT : 1f);
        assertTrue(byId(thin, p.id()).yaw() < 0f,
            "a lone preferred block does not outrank a face of ordinary ones");
    }

    // --- the Weigher mechanism itself. There is no floor discount in production any more
    // (a FLOOR_WEIGHT of 0.35 existed for one afternoon and was cut — vertical discipline
    // belongs to permission and to the scan band, not to pass scoring). PREFERRED_WEIGHT
    // still rides on this machinery, so a fractional weigher is pinned here generically.

    /** An arbitrary sub-unit weight; the machinery must not care what it means. */
    private static final float DISCOUNT = 0.35f;

    @Test
    void a_discounted_block_counts_a_fraction_toward_a_harvest() {
        List<Candidate> pool = List.of(at(20f), at(10f));
        // Endpoint full weight, the block it crosses discounted.
        assertEquals(1f + DISCOUNT,
            SweepPassPolicy.harvest(pool, 0f, 0f, byId(pool, 20L),
                (SweepPassPolicy.Weigher) id -> id == 10L ? DISCOUNT : 1f),
            1e-5f);
        // ...and a discounted ENDPOINT is discounted too, not just what it crosses.
        assertEquals(2f * DISCOUNT,
            SweepPassPolicy.harvest(pool, 0f, 0f, byId(pool, 20L),
                (SweepPassPolicy.Weigher) id -> DISCOUNT),
            1e-5f);
    }

    @Test
    void a_weight_can_outrank_the_committed_direction() {
        // Two equally long, equally placed runs; geometry is identical, so only the
        // weight can decide. The committed direction points at the discounted side, so
        // this also shows a weight outranks the direction bonus rather than tying with it.
        List<Candidate> pool = new ArrayList<>();
        for (float y = 5f; y <= 30f; y += 5f) pool.add(at(y));    // ids 5..30 — full weight
        for (float y = -5f; y >= -30f; y -= 5f) pool.add(at(y));  // ids -5..-30 — discounted

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(pool, 0f, 0f, -1, CAP,
            (SweepPassPolicy.Weigher) id -> id < 0 ? DISCOUNT : 1f);

        assertNotNull(p);
        assertTrue(byId(pool, p.id()).yaw() > 0f, "the full-weight side must win");
    }

    @Test
    void a_uniformly_discounted_pool_still_yields_a_pass() {
        // A weigher must never make a pool unselectable: at weight zero every candidate
        // scores 0/turn and the miner is stranded with the only thing left to mine
        // invisible to it. A uniform discount must also leave the internal ordering
        // exactly as an unweighted pick would have it.
        List<Candidate> pool = List.of(at(10f), at(20f), at(30f));
        SweepPassPolicy.Weigher uniform = id -> DISCOUNT;

        SweepPassPolicy.Pass discounted = SweepPassPolicy.pick(pool, 0f, 0f, 1, CAP, uniform);
        SweepPassPolicy.Pass plain = SweepPassPolicy.pick(pool, 0f, 0f, 1, CAP);

        assertNotNull(discounted);
        assertEquals(plain.id(), discounted.id(),
            "a uniform discount must not reorder a pool");
    }

    @Test
    void a_steep_pass_is_not_credited_with_blocks_it_would_not_cross() {
        // Yaw degrees are nearly free at a steep pitch, so a "corridor" measured in raw
        // degrees would sweep up half the sector. The harvest is measured on screen.
        List<Candidate> steep = List.of(at(0f, 85f), at(40f, 85f));
        assertEquals(1, SweepPassPolicy.harvest(steep, 0f, 85f, byId(steep, (long) (40f * 1000f + 85f))),
            "40 degrees of yaw at pitch 85 is ~3.5 degrees of screen travel, not 40");
    }

    @Test
    void reverses_only_when_the_committed_side_is_exhausted() {
        // The right side is clear, so the pass ends and the head sweeps back — one
        // controlled reversal at the end of a pass, which is what a hand does.
        List<Candidate> pool = List.of(at(10f), at(25f));

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(pool, 40f, 0f, 1, CAP);

        assertEquals(10f, byId(pool, p.id()).yaw()); // farthest LEFT within the cap
        assertEquals(-1, p.direction());
    }

    @Test
    void re_aims_by_the_smallest_turn_when_nothing_is_within_the_cap() {
        // Front cleared, only far side mass left: the turn is forced, so take the
        // SMALLEST one available instead of the farthest (which is the 500 deg/s
        // whip the sweep must never make).
        List<Candidate> pool = List.of(at(75f), at(-120f));

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(pool, 0f, 0f, -1, CAP);

        assertEquals(75f, byId(pool, p.id()).yaw());
        assertEquals(1, p.direction()); // and the sweep now travels that way
    }

    @Test
    void the_cap_is_measured_the_short_way_round_the_seam() {
        // Yaw accumulates without bound (the no-wrap invariant), so a head at 350°
        // and a block at 10° are 20° apart, not 340°.
        List<Candidate> pool = List.of(at(10f));

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(pool, 350f, 0f, 1, CAP);

        assertNotNull(p);
        assertEquals(10f, byId(pool, p.id()).yaw());
    }

    @Test
    void a_forced_re_aim_commits_the_sweep_to_the_side_it_turned_to() {
        // The thin-face / empty-sector fallback the miner uses when the working
        // sector has nothing left. It must leave the sweep committed to the side it
        // just turned to — otherwise the pass that follows immediately turns back
        // across the blocks it was sent to mine.
        List<Candidate> pool = List.of(at(-60f), at(-95f));

        SweepPassPolicy.Pass p = SweepPassPolicy.reAim(pool, 0f, 0f, 1);

        assertEquals(-60f, byId(pool, p.id()).yaw()); // smallest turn, not the farthest
        assertEquals(-1, p.direction());
    }

    @Test
    void returns_null_for_an_empty_pool() {
        assertNull(SweepPassPolicy.pick(List.of(), 0f, 0f, 1, CAP));
    }

    @Test
    void sweeping_a_face_never_whips_edge_to_edge() {
        // The regression this policy exists for. A dense face spanning the whole
        // working sector (blocks every 5° across +-45), swept for 12 passes with the
        // mass constantly refed (the creep keeps pushing new blocks into reach, so
        // the candidate set does not thin out). The old "farthest in the sector"
        // rule reversed on EVERY pass — a ~90 deg whip three times a second, the
        // "turns 360" the user reported. Each commanded turn must now stay inside
        // the cap, and the head must cross the face in passes, not oscillate.
        List<Candidate> pool = new ArrayList<>();
        for (float y = -45f; y <= 45f; y += 5f) pool.add(at(y));

        float head = 0f;
        int dir = 1;
        int reversals = 0;
        int lastTurnSign = 0;
        float worstTurn = 0f;
        for (int i = 0; i < 12; i++) {
            SweepPassPolicy.Pass p = SweepPassPolicy.pick(pool, head, 0f, dir, CAP);
            assertNotNull(p);
            float yaw = byId(pool, p.id()).yaw();
            // Measure the turn the HEAD is actually commanded to make, not the
            // policy's own bookkeeping — that is what the player sees.
            float turn = SweepAimController.wrapDegrees(yaw - head);
            worstTurn = Math.max(worstTurn, Math.abs(turn));
            int sign = turn < 0 ? -1 : 1;
            if (lastTurnSign != 0 && sign != lastTurnSign) reversals++;
            lastTurnSign = sign;
            head = yaw;
            dir = p.direction();
        }

        assertTrue(worstTurn <= CAP, "commanded turn " + worstTurn + " exceeded the stroke cap");
        // A 90 deg face crossed in <=50 deg passes takes two passes per traverse, so
        // 12 passes can reverse at most 6 times. The old rule reversed on EVERY pass
        // (11 of 11) with a 90 deg swing each time — that is the reported spin.
        assertTrue(reversals <= 6, "sweep reversed " + reversals + " times in 12 passes");
    }

    /** The veto floor the miner ships with. */
    private static final float FLOOR = SweepPassPolicy.MIN_TURN_VALUE;

    @Test
    void reAim_refuses_a_lone_block_across_the_face() {
        // The reported case, in the branch it actually comes from: pick() is bounded by
        // SWEEP_MAX_STROKE_DEG (50), so a 60-degree turn can only ever be a reAim — and
        // reAim had no worth test at all. 1 / (3600/50 + 15) = 0.0115.
        List<Candidate> pool = List.of(at(60f));

        assertNull(SweepPassPolicy.reAim(pool, 0f, 0f, 1, FLOOR));
    }

    @Test
    void reAim_still_takes_a_block_in_front_of_the_face() {
        // The guard against the veto degenerating into "never finish anything". A single
        // block 20 degrees off is one a player plainly glances at: 1 / (400/50 + 15) =
        // 0.0435, over the floor.
        List<Candidate> pool = List.of(at(20f));

        SweepPassPolicy.Pass p = SweepPassPolicy.reAim(pool, 0f, 0f, 1, FLOOR);

        assertNotNull(p);
        assertEquals(20f, byId(pool, p.id()).yaw());
    }

    @Test
    void a_wide_pass_that_harvests_is_still_flown() {
        // Regression guard for the ~20 BPS lawnmower. Four collinear blocks out to 45
        // degrees harvest 4 for one turn: 4 / (2025/50 + 15) = 0.072, well over.
        List<Candidate> pool = List.of(at(15f), at(25f), at(35f), at(45f));

        SweepPassPolicy.Pass p =
            SweepPassPolicy.pick(pool, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, FLOOR);

        assertNotNull(p);
        assertEquals(45f, byId(pool, p.id()).yaw());
    }

    @Test
    void a_wide_two_block_swing_loses_to_a_near_single_block() {
        // The inversion that the whole design rests on. On the LINEAR ranking metric two
        // blocks at 45 degrees (2/60 = 0.033) rate ABOVE one block at 20 (1/35 = 0.029),
        // so no single linear floor can refuse the swing while keeping the glance. The
        // squared turn cost reverses them: 0.036 against 0.0435. Flatten TURN_COST_SCALE
        // back to a linear term and this test is the one that fails.
        List<Candidate> wide = List.of(at(40f), at(45f));
        List<Candidate> near = List.of(at(20f));

        assertNull(SweepPassPolicy.pick(wide, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, FLOOR));
        assertNotNull(SweepPassPolicy.pick(near, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, FLOOR));
    }

    @Test
    void the_veto_does_not_count_a_preferred_block_twice() {
        // Production ALWAYS passes a weigher (body-level blocks count PREFERRED_WEIGHT),
        // so this is the call that matters and it is where the weight quietly leaked into
        // the veto. Ranking and vetoing ask different questions: the weight decides which
        // pass is better, and belongs there; whether a swing is worth making at all does
        // not care what level the block sits at. Weighted, a lone body-level block was
        // worth 2/(1600/50+15) = 0.043 and the head was flown 40 degrees for it —
        // unweighted it is 0.021, well under the floor.
        List<Candidate> lone = List.of(at(40f));
        SweepPassPolicy.Weigher bodyLevel = id -> SweepPassPolicy.PREFERRED_WEIGHT;

        assertNull(SweepPassPolicy.pick(lone, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, FLOOR));
        assertNull(SweepPassPolicy.pick(lone, 0f, 0f, 1, CAP, bodyLevel, FLOOR),
            "a lone body-level block is one block as far as the veto is concerned");

        // ...and the veto has not become "refuse everything with a weigher": a turn that
        // pays on its own unweighted count is still flown. 1 / (225/50 + 15) = 0.051.
        assertNotNull(SweepPassPolicy.pick(List.of(at(15f)), 0f, 0f, 1, CAP, bodyLevel, FLOOR));
    }

    @Test
    void a_zero_floor_is_todays_behaviour() {
        // The overloads without a floor must not change what they do, or every other test
        // in this class is asserting something new.
        List<Candidate> pool = List.of(at(60f));

        assertNotNull(SweepPassPolicy.reAim(pool, 0f, 0f, 1, 0f));
        assertNotNull(SweepPassPolicy.reAim(pool, 0f, 0f, 1));
    }

    @Test
    void turn_worth_charges_a_wide_turn_more_than_proportionally() {
        // The squared cost stated as a property rather than as magic numbers: tripling
        // the turn must cut the worth by more than three. 20 degrees is worth 0.0435,
        // 60 degrees 0.0115 — comfortably under a third, so the assertion does not sit
        // on a rounding edge the way a doubling comparison would.
        float near = SweepPassPolicy.turnWorth(1f, 20f);
        float far = SweepPassPolicy.turnWorth(1f, 60f);

        assertTrue(far < near / 3f, "a tripled turn must cost more than triple");
    }
}
