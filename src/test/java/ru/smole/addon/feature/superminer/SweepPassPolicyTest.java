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

    // ---- what a pass HARVESTS vs what it merely CROSSES -----------------------

    /** A block the tool cannot take down in the one tick a pass gives it. */
    private static Candidate slow(float yaw) {
        return new Candidate((long) yaw, yaw, 0f, 0f, 36);
    }

    @Test
    void a_pass_is_not_credited_with_blocks_it_only_crosses_and_cannot_break() {
        // The whole point of aiming FAR is that the glide line breaks everything between,
        // and that is true only of blocks the tool one-shots. Vanilla's destroyProgress
        // resets on every switch, so a slow block crossed for one tick is a slow block
        // that does not break — counting it prices a pass by breaks it will never make.
        List<Candidate> pool = List.of(slow(15f), slow(25f), slow(35f), slow(45f));

        assertEquals(1f, SweepPassPolicy.harvest(pool, 0f, 0f, byId(pool, 45L)),
            "only the endpoint is actually broken by this pass");
    }

    @Test
    void the_endpoint_counts_however_slow_it_is() {
        // The endpoint is the one block the sweep does not merely cross: it lands there,
        // and the aim commit holds it until it breaks. See AimCommitPolicy.
        List<Candidate> lone = List.of(slow(20f));
        assertEquals(1f, SweepPassPolicy.harvest(lone, 0f, 0f, byId(lone, 20L)));
        assertEquals(SweepPassPolicy.PREFERRED_WEIGHT,
            SweepPassPolicy.harvest(lone, 0f, 0f, byId(lone, 20L),
                (SweepPassPolicy.Weigher) id -> SweepPassPolicy.PREFERRED_WEIGHT));
    }

    @Test
    void a_slow_face_is_swept_nearest_first() {
        // The reported behaviour, one layer up: with every pass harvesting exactly its
        // endpoint, value = 1/(turn + REAIM_COST) is maximised by the SMALLEST turn, so
        // the far endpoint stops winning and the head stops flying across mass it cannot
        // break on the way. Nothing here special-cases "slow" — the metric does it.
        List<Candidate> pool = List.of(slow(15f), slow(25f), slow(35f), slow(45f));

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(pool, 0f, 0f, 1, CAP);

        assertNotNull(p);
        assertEquals(15f, byId(pool, p.id()).yaw(), "the nearest, not the farthest");
    }

    @Test
    void the_same_face_one_shot_still_aims_far() {
        // The other half of the same assertion, and the regression guard for the ~20 BPS
        // lawnmower: identical geometry, blocks the tool one-shots, far endpoint wins.
        List<Candidate> pool = List.of(at(15f), at(25f), at(35f), at(45f));

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(pool, 0f, 0f, 1, CAP);

        assertEquals(45f, byId(pool, p.id()).yaw());
    }

    @Test
    void a_pass_over_one_shot_mass_outranks_an_equally_long_one_over_slow_mass() {
        // Mixed face: the metric now prefers the corridor that actually pays, rather than
        // treating two identical-looking lines as identical.
        List<Candidate> fast = List.of(at(15f), at(25f), at(35f), at(45f));
        List<Candidate> mixed = new ArrayList<>(fast);
        for (float yaw : new float[]{-15f, -25f, -35f, -45f}) mixed.add(slow(yaw));

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(mixed, 0f, 0f, 1, CAP);

        assertEquals(45f, byId(mixed, p.id()).yaw(), "sweep the mass that breaks");
    }

    @Test
    void what_the_pass_crosses_is_still_counted_whole_for_the_worth_veto() {
        // Ranking and vetoing ask different questions — the same split the preferred
        // weight already lives on. "Which pass breaks the most" must not count mass the
        // glide cannot break; "is there anything over there worth turning for" is about
        // the mass being there at all, and re-pricing it would move a floor tuned on a
        // one-shot mine for reasons that have nothing to do with this change.
        List<Candidate> pool = List.of(slow(15f), slow(25f), slow(35f), slow(45f));

        assertEquals(4f, SweepPassPolicy.crossed(pool, 0f, 0f, byId(pool, 45L)));
        assertEquals(4f, SweepPassPolicy.crossed(
            List.of(at(15f), at(25f), at(35f), at(45f)), 0f, 0f, at(45f)),
            "and it is the pre-existing count, unchanged for one-shot mass");
    }

    @Test
    void a_dense_slow_face_is_not_vetoed_into_walking_away() {
        // The veto's escape is expensive — a MINING ban plus a cluster exclusion — and a
        // face of slow mass right in front is not a face worth leaving. The nearest block
        // of a dense slow wall is a turn the miner plainly makes: 1 / (225/50 + 15).
        List<Candidate> pool = List.of(slow(15f), slow(25f), slow(35f), slow(45f));

        SweepPassPolicy.Pass p =
            SweepPassPolicy.pick(pool, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, FLOOR);

        assertNotNull(p);
        assertEquals(15f, byId(pool, p.id()).yaw());
    }

    // ---- what a slow ENDPOINT costs the pass that ends on it -------------------

    /** The charge at the default sweep-speed of 500 deg/s. */
    private static final float LATCH = 25f;

    /** A candidate with an explicit break time. Ids follow the at() convention. */
    private static Candidate ticks(float yaw, int breakTicks) {
        return new Candidate((long) yaw, yaw, 0f, 0f, breakTicks);
    }

    @Test
    void a_one_shot_block_outranks_a_nearer_one_the_tool_cannot_one_shot() {
        // The report. Iron shovel Eff III: sand is 1 tick, gravel is 2 — so the gravel
        // parks the head for an extra tick, which at 500 deg/s is 25 degrees of travel it
        // never got charged for. Gravel: 1/(2+15+25) = 0.0238. Sand: 1/(10+15) = 0.0400.
        List<Candidate> pool = List.of(ticks(2f, 2), ticks(10f, 1));

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(
            pool, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, 0f, LATCH);

        assertEquals(10f, byId(pool, p.id()).yaw(), "the block that breaks in one tick");
    }

    @Test
    void and_that_is_the_behaviour_being_changed() {
        // The same pool with no charge picks the gravel — so the test above is asserting a
        // change rather than passing vacuously on geometry that already favoured the sand.
        List<Candidate> pool = List.of(ticks(2f, 2), ticks(10f, 1));

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(
            pool, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, 0f, 0f);

        assertEquals(2f, byId(pool, p.id()).yaw());
    }

    @Test
    void the_preference_is_a_trade_and_not_a_filter() {
        // Past ~25 degrees of extra turn, eating the gravel under the crosshair really is
        // the better deal. Gravel: 1/(2+15+25) = 0.0238. Sand at 40: 1/(40+15) = 0.0182.
        List<Candidate> pool = List.of(ticks(2f, 2), ticks(40f, 1));

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(
            pool, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, 0f, LATCH);

        assertEquals(2f, byId(pool, p.id()).yaw(),
            "a lone fast block across the face is not worth the turn");
    }

    @Test
    void a_one_shot_mine_ranks_exactly_as_it_did() {
        // The regression guard for the ~20 BPS lawnmower: every charge is identically
        // zero, so the metric is the one the measurement was taken on.
        List<Candidate> pool = List.of(at(15f), at(25f), at(35f), at(45f));

        SweepPassPolicy.Pass charged = SweepPassPolicy.pick(
            pool, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, 0f, LATCH);
        SweepPassPolicy.Pass plain = SweepPassPolicy.pick(pool, 0f, 0f, 1, CAP);

        assertEquals(plain.id(), charged.id());
        assertEquals(45f, byId(pool, charged.id()).yaw(), "still the far endpoint");
    }

    @Test
    void a_uniformly_slow_mine_ranks_exactly_as_it_did() {
        // Every charge is identically EQUAL, so only the absolute values shrink and
        // nothing reads those. The face is still swept nearest-first.
        List<Candidate> pool = List.of(slow(15f), slow(25f), slow(35f), slow(45f));

        SweepPassPolicy.Pass charged = SweepPassPolicy.pick(
            pool, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, 0f, LATCH);
        SweepPassPolicy.Pass plain = SweepPassPolicy.pick(pool, 0f, 0f, 1, CAP);

        assertEquals(plain.id(), charged.id());
        assertEquals(15f, byId(pool, charged.id()).yaw());
    }

    @Test
    void a_very_slow_face_falls_back_to_the_far_end() {
        // The documented bound of the relative tie threshold, asserted rather than assumed.
        // At 300 ticks the charge is 7475 degrees and the adjacent relative gap is 1.3e-3,
        // under VALUE_EPS — so every pass reads as tied and the last tie-break tier takes the
        // longest turn. Accepted: the detour is ~1.2 ticks against a fifteen-second block.
        List<Candidate> pool = List.of(
            ticks(15f, 300), ticks(25f, 300), ticks(35f, 300), ticks(45f, 300));

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(
            pool, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, 0f, LATCH);

        assertEquals(45f, byId(pool, p.id()).yaw());
    }

    @Test
    void reAim_turns_to_the_cheapest_block_not_the_nearest() {
        // The thin-face branch never looked at breakTicks at all. A 3-tick block at 10
        // degrees costs 10 + 50; a one-shot at 20 costs 20.
        List<Candidate> pool = List.of(ticks(10f, 3), ticks(20f, 1));

        SweepPassPolicy.Pass charged = SweepPassPolicy.reAim(pool, 0f, 0f, 1, 0f, LATCH);
        SweepPassPolicy.Pass plain = SweepPassPolicy.reAim(pool, 0f, 0f, 1, 0f, 0f);

        assertEquals(20f, byId(pool, charged.id()).yaw());
        assertEquals(10f, byId(pool, plain.id()).yaw(), "and that is what it used to do");
    }

    @Test
    void the_stroke_cap_still_measures_the_raw_turn() {
        // The cap is how far the head may PHYSICALLY swing in one pass; a virtual cost has
        // no business shortening it. A 2-tick block at 45 is inside the 50-degree cap and
        // must stay eligible even though its charged cost is 70. Were the cap applied to
        // the cost, the loop would come up empty and the reAim fallback would answer 60.
        List<Candidate> pool = List.of(ticks(45f, 2), ticks(60f, 1));

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(
            pool, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, 0f, LATCH);

        assertEquals(45f, byId(pool, p.id()).yaw());
    }

    @Test
    void the_forced_re_aim_is_charged_too() {
        // Nothing clears the stroke cap, so pick() falls through to reAim — and that branch
        // must price the endpoint the same way the pass did, or a forced turn behaves one way
        // through pick() and another way called directly. A 3-tick block at 60 costs 60 + 50.
        List<Candidate> pool = List.of(ticks(60f, 3), ticks(75f, 1));

        SweepPassPolicy.Pass charged = SweepPassPolicy.pick(
            pool, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, 0f, LATCH);
        SweepPassPolicy.Pass plain = SweepPassPolicy.pick(
            pool, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, 0f, 0f);

        assertEquals(75f, byId(pool, charged.id()).yaw());
        assertEquals(60f, byId(pool, plain.id()).yaw(), "and that is what it used to do");
    }

    @Test
    void the_pick_veto_still_measures_the_raw_turn() {
        // "Is this swing worth making at all" is not the same question as "which of these
        // passes is better", and the escape from a refused face is dear — a MINING ban
        // plus a cluster exclusion. A face of slow mass right in front is not a face worth
        // leaving, so the floor must judge the 20-degree turn on its 20 degrees:
        // 1/(400/50+15) = 0.0435, over the floor. Charged, it would be refused.
        assertNotNull(SweepPassPolicy.pick(
            List.of(slow(20f)), 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, FLOOR, LATCH));

        // ...and it has not become "accept everything slow": the same block at 40 degrees
        // is refused at the same boundary a one-shot block is. 1/(1600/50+15) = 0.0213.
        assertNull(SweepPassPolicy.pick(
            List.of(slow(40f)), 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, FLOOR, LATCH));
        assertNull(SweepPassPolicy.pick(
            List.of(at(40f)), 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, FLOOR, LATCH));
    }

    @Test
    void the_charge_never_turns_an_accepted_swing_into_a_refusal() {
        // The charge stays out of the veto's arithmetic but it picks the candidate the veto
        // judges, so it can still cause a refusal on its own. Uncharged the winner is the
        // slow block 5 degrees off (1/(25/50+15) = 0.0645, over the floor) and the pass is
        // flown; charged, the one-shot block at 45 wins the ranking and is refused
        // (1/(2025/50+15) = 0.0180) — which would ban MINING and exclude the cluster, off a
        // face with three minable blocks in front of the body.
        List<Candidate> pool = List.of(slow(-5f), slow(-10f), slow(-15f), at(45f));

        SweepPassPolicy.Pass p = SweepPassPolicy.pick(
            pool, 0f, 0f, 1, CAP, SweepPassPolicy.UNIFORM, FLOOR, LATCH);

        assertNotNull(p, "a refusal here abandons a workable face");
        assertEquals(-5f, byId(pool, p.id()).yaw());
    }

    @Test
    void the_reAim_veto_still_measures_the_raw_angle() {
        // Same split, one branch over: charging the veto the cost rather than the angle
        // would pull the "follow a straggler out to about 23 degrees" boundary inward for
        // slow blocks only — a throughput charge quietly deciding an abandonment question.
        assertNotNull(SweepPassPolicy.reAim(List.of(slow(20f)), 0f, 0f, 1, FLOOR, LATCH));
        assertNull(SweepPassPolicy.reAim(List.of(slow(60f)), 0f, 0f, 1, FLOOR, LATCH));
    }

    @Test
    void the_charge_never_turns_an_accepted_re_aim_into_a_refusal() {
        // The pick() invariant, in the branch a thin face actually takes. Charged, the
        // one-shot at 45 is the cheapest (45 against 5 + 875) and is refused at
        // 1/(2025/50 + 15) = 0.018; uncharged the slow block 5 degrees off wins and clears
        // the floor at 1/(25/50 + 15) = 0.065. Refusing here excludes the cluster and walks
        // the miner off a block it is already looking at.
        List<Candidate> pool = List.of(slow(-5f), at(45f));

        SweepPassPolicy.Pass p = SweepPassPolicy.reAim(pool, 0f, 0f, 1, FLOOR, LATCH);

        assertNotNull(p);
        assertEquals(-5f, byId(pool, p.id()).yaw());
    }

    @Test
    void the_uncharged_overloads_are_todays_behaviour() {
        // Every existing call site and every other test in this class goes through these,
        // so they must not move.
        List<Candidate> pool = List.of(ticks(2f, 2), ticks(10f, 1));

        assertEquals(SweepPassPolicy.pick(pool, 0f, 0f, 1, CAP).id(),
            SweepPassPolicy.pick(pool, 0f, 0f, 1, CAP,
                SweepPassPolicy.UNIFORM, 0f, 0f).id());
        assertEquals(SweepPassPolicy.reAim(pool, 0f, 0f, 1).id(),
            SweepPassPolicy.reAim(pool, 0f, 0f, 1, 0f, 0f).id());
    }
}
