package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The slow noise behind long-horizon drift.
 *
 * <p>Same Ornstein-Uhlenbeck shape as {@link RotationJitter}, six hundred times slower: the
 * miner's heading should be recognisably the same for a stretch of mining and recognisably
 * different a quarter of an hour later. Per-tick variation is {@code HeadDriver}'s job and
 * already exists.
 *
 * <p>The property that carries the whole design is BOUNDEDNESS. The budget is what keeps the
 * throughput ceiling intact, so a readout that could exceed its bound on an unlucky draw would
 * make the guarantee a hope. Both readouts clamp inside the class, not at the call site.
 */
class DriftFieldTest {

    /** One client tick. */
    private static final double TICK = 0.05;

    @Test
    void the_bias_never_exceeds_the_budget_and_is_never_a_discount() {
        DriftField f = new DriftField(new Random(11));
        double budget = 6.0;
        for (int i = 0; i < 20000; i++) {
            f.advance(TICK);
            for (double[] dir : new double[][] {{1, 0}, {0, 1}, {-1, 0}, {0, -1}, {3, 4}, {-7, 2}}) {
                double b = f.biasDeg(dir[0], dir[1], budget);
                assertTrue(b >= 0.0, "bias " + b + " was a discount");
                assertTrue(b <= budget + 1e-9, "bias " + b + " exceeded budget " + budget);
            }
        }
    }

    @Test
    void the_spread_between_two_directions_is_at_most_one_budget() {
        // This is the arithmetic the ceiling guarantee rests on: the worst case a candidate
        // can be mis-ordered by is one budget, not two. A two-sided bias would double it.
        DriftField f = new DriftField(new Random(23));
        double budget = 6.0;
        for (int i = 0; i < 20000; i++) {
            f.advance(TICK);
            double a = f.biasDeg(1, 0, budget);
            double b = f.biasDeg(-1, 0, budget);
            assertTrue(Math.abs(a - b) <= budget + 1e-9,
                "spread " + Math.abs(a - b) + " exceeded budget " + budget);
        }
    }

    @Test
    void a_zero_budget_turns_the_drift_off() {
        DriftField f = new DriftField(new Random(5));
        for (int i = 0; i < 1000; i++) {
            f.advance(TICK);
            assertEquals(0.0, f.biasDeg(1, 0, 0.0), 0.0);
            assertEquals(0.0, f.biasDeg(0, 1, 0.0), 0.0);
        }
    }

    @Test
    void a_direction_of_zero_length_gets_no_bias() {
        // A block at the eye has no bearing to prefer or avoid. Must not divide by zero.
        DriftField f = new DriftField(new Random(6));
        f.advance(TICK);
        assertEquals(0.0, f.biasDeg(0, 0, 6.0), 0.0);
    }

    @Test
    void the_preference_actually_moves_and_is_not_periodic() {
        DriftField f = new DriftField(new Random(7));
        double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
        for (int i = 0; i < 60000; i++) {   // 50 minutes of ticks
            f.advance(TICK);
            double v = f.biasDeg(1, 0, 6.0);
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        assertTrue(max - min > 3.0,
            "the preference barely moved over 50 minutes: spread " + (max - min));
    }

    @Test
    void it_holds_its_heading_across_a_minute_and_forgets_it_across_an_hour() {
        // The point of the whole design: correlated over minutes, decorrelated over an hour.
        DriftField f = new DriftField(new Random(13));
        for (int i = 0; i < 4000; i++) f.advance(TICK);   // let it settle

        double start = f.biasDeg(1, 0, 6.0);
        for (int i = 0; i < 600; i++) f.advance(TICK);    // 30 seconds
        double afterHalfMinute = f.biasDeg(1, 0, 6.0);
        for (int i = 0; i < 72000; i++) f.advance(TICK);  // an hour
        double afterAnHour = f.biasDeg(1, 0, 6.0);

        assertTrue(Math.abs(afterHalfMinute - start) < Math.abs(afterAnHour - start),
            "half a minute (" + Math.abs(afterHalfMinute - start)
                + ") should stay closer than an hour (" + Math.abs(afterAnHour - start) + ")");
    }

    @Test
    void two_seeds_walk_different_paths() {
        // Two sessions on the same geometry must not dig the same hole.
        DriftField a = new DriftField(new Random(1));
        DriftField b = new DriftField(new Random(2));
        for (int i = 0; i < 6000; i++) { a.advance(TICK); b.advance(TICK); }
        assertNotEquals(a.biasDeg(1, 0, 6.0), b.biasDeg(1, 0, 6.0), 1e-6);
    }

    @Test
    void leftover_stays_inside_its_bound() {
        DriftField f = new DriftField(new Random(17));
        for (int i = 0; i < 20000; i++) {
            f.advance(TICK);
            int v = f.leftover(3);
            assertTrue(v >= 0 && v <= 3, "leftover " + v + " outside 0..3");
        }
    }

    @Test
    void a_leftover_bound_of_zero_is_the_old_behaviour() {
        // DESCEND_LEFTOVER_MAX was 0 and layers came out perfectly clean. Passing 0 must
        // reproduce that exactly, so the setting can be turned off without a second branch.
        DriftField f = new DriftField(new Random(19));
        for (int i = 0; i < 2000; i++) {
            f.advance(TICK);
            assertEquals(0, f.leftover(0));
            assertEquals(0, f.leftover(-1));
        }
    }

    @Test
    void leftover_uses_its_whole_range_over_a_long_run() {
        DriftField f = new DriftField(new Random(29));
        boolean sawLow = false, sawHigh = false;
        for (int i = 0; i < 120000; i++) {
            f.advance(TICK);
            int v = f.leftover(3);
            if (v == 0) sawLow = true;
            if (v == 3) sawHigh = true;
        }
        assertTrue(sawLow, "never left a clean layer over 100 minutes");
        assertTrue(sawHigh, "never left the maximum over 100 minutes");
    }

    @Test
    void reset_returns_it_to_the_middle() {
        DriftField f = new DriftField(new Random(31));
        for (int i = 0; i < 10000; i++) f.advance(TICK);
        f.reset();
        // At rest the preference has no direction, so no direction is penalised over another.
        assertEquals(f.biasDeg(1, 0, 6.0), f.biasDeg(-1, 0, 6.0), 1e-9);
    }

    @Test
    void a_non_positive_step_changes_nothing() {
        DriftField f = new DriftField(new Random(37));
        for (int i = 0; i < 100; i++) f.advance(TICK);
        double before = f.biasDeg(1, 0, 6.0);
        f.advance(0.0);
        f.advance(-1.0);
        assertEquals(before, f.biasDeg(1, 0, 6.0), 0.0);
    }

    @Test
    void the_shipped_default_is_the_one_the_settings_use() {
        // Zero, not the 6.0 an earlier draft shipped -- and zero because the free band it
        // would spend from has never been MEASURED in the field, not because there is no
        // band. There is: a face hop is under SweepRetargetPolicy.MIN_STROKE_DEG, so the
        // head crosses it at the flat sweep-speed/20 and about 8.7 degrees are free at the
        // working stand-off (AimCostPolicyTest pins that). Two drafts got the arithmetic
        // wrong on the way here, which is the reason to make the operator opt in with a
        // reading in front of them rather than to ship a computed default.
        assertEquals(0.0, DriftField.DEFAULT_BIAS_DEG, 0.0);
        assertEquals(180.0, DriftField.TAU_SEC, 0.0);
    }
}
