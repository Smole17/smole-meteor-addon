package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The price of aiming at a block, in degrees of head travel, so that
 * {@link SweepAimController#tick} can add it to the degrees the head must turn to get
 * there and compare two candidates on one number.
 *
 * <p>Degrees are the unit because the head is the scarce resource. Measured 2026-08-30
 * over 8517 diag windows of a black_wool mine worked with shears — 128k breaks, the
 * sessions without grind-still — degrees of head travel per block is what predicts
 * throughput, at r = +0.589 against ticks per block (t = 67):
 *
 * <pre>
 * deg/blk   windows   ticks/blk   BPS   mean aim distance
 *  10-20      2701       2.29     8.72        3.09
 *  20-30      2839       2.48     8.05        2.39
 *  30-40      1283       3.12     6.41        2.13
 *  40-60       919       4.05     4.94        2.02
 *  60-90       361       6.48     3.09        2.02
 * </pre>
 *
 * <p>The second column of that table is the whole finding: the windows that cost the most
 * head travel per block are the ones mined CLOSEST, and a block's angular size is exactly
 * why — 2*atan(0.5/d) is 28 degrees at two blocks and 14 at four. Mining at arm's length
 * is not a taste; it is half the head travel per block.
 */
class AimCostPolicyTest {

    private static final float DEG_PER_TICK = 45f;
    private static final double RANGE = 4.5;

    @Test
    @DisplayName("a block's angular size is what one hop along the face costs")
    void hopIsTheBlockSubtend() {
        // 2*atan(0.5/d), the angle a one-block face fills at distance d from the eye.
        assertEquals(53.13, AimCostPolicy.hopDeg(0.5), 0.01, "touching it");
        assertEquals(28.07, AimCostPolicy.hopDeg(1.5), 0.01, "two blocks off");
        assertEquals(14.25, AimCostPolicy.hopDeg(3.5), 0.01, "four blocks off");
    }

    @Test
    @DisplayName("the hop is measured to the block's centre, not to its near face")
    void hopMeasuresFromCentre() {
        // reachDistSq gives the distance to the NEAREST point of the AABB, which is zero
        // when the player stands in contact; the angle belongs to the centre, half a block
        // further out. So a block whose near face is half a block away has its centre at
        // one block, and fills the 53 degrees a block fills at one block.
        assertEquals(AimCostPolicy.hopDeg(0.5), 2.0 * Math.toDegrees(Math.atan(0.5 / 1.0)), 1e-9);
        // In contact the centre is half a block off and the block fills a right angle.
        // Bounded rather than infinite is the only property the caller needs: a candidate
        // the player is standing inside must still be ordered against the others.
        assertEquals(90.0, AimCostPolicy.hopDeg(0.0), 1e-9);
        assertTrue(AimCostPolicy.hopDeg(-1.0) <= 90.0, "and nothing behind the eye beats it");
    }

    @Test
    @DisplayName("mining further out costs less head travel per block")
    void furtherIsCheaper() {
        double near = AimCostPolicy.hopDeg(1.5);
        double mid = AimCostPolicy.hopDeg(2.5);
        double far = AimCostPolicy.hopDeg(3.5);
        assertTrue(mid < near, "three blocks beats two");
        assertTrue(far < mid, "four beats three");
        assertEquals(2.0, near / far, 0.05, "and two blocks costs twice what four does");
    }

    @Test
    @DisplayName("one tick of grinding is priced at one tick of head travel")
    void breakTicksArePricedInDegrees() {
        // The score this feeds is minimised against angular distance, so a tick has to be
        // worth the degrees the head could have turned in it. Anything less and a block the
        // tool grinds looks as cheap as one it takes off in a hit.
        double one = AimCostPolicy.costDeg(1, 2.5, RANGE, DEG_PER_TICK);
        double two = AimCostPolicy.costDeg(2, 2.5, RANGE, DEG_PER_TICK);
        assertEquals(DEG_PER_TICK, two - one, 1e-6);
    }

    @Test
    @DisplayName("a one-shot block within a tick's turn of the head beats a grind under it")
    void oneShotWinsWhenItIsCloseInAngle() {
        // The whole score: degrees to turn + this cost. A one-shot block 30 degrees away
        // is 30 + 45 + hop; the two-tick block already under the crosshair is 0 + 90 + hop.
        double oneShotAcross = 30.0 + AimCostPolicy.costDeg(1, 2.5, RANGE, DEG_PER_TICK);
        double grindUnderfoot = 0.0 + AimCostPolicy.costDeg(2, 2.5, RANGE, DEG_PER_TICK);
        assertTrue(oneShotAcross < grindUnderfoot, "worth the turn");
    }

    @Test
    @DisplayName("but never across the room for it")
    void oneShotLosesWhenTheTurnCostsMoreThanTheGrind() {
        double oneShotAcross = 120.0 + AimCostPolicy.costDeg(1, 2.5, RANGE, DEG_PER_TICK);
        double grindUnderfoot = 0.0 + AimCostPolicy.costDeg(2, 2.5, RANGE, DEG_PER_TICK);
        assertTrue(grindUnderfoot < oneShotAcross, "two ticks beats a 120-degree turn");
    }

    @Test
    @DisplayName("the last of the reach gives the whole distance advantage back")
    void theEdgeOfReachIsNotPreferred() {
        // A block at the very edge is one step of the body from being out of reach, and a
        // break it refuses costs more than the hop ever saved. The penalty is sized to
        // cancel the advantage exactly at full range, so the preferred radius is the last
        // comfortable one rather than the furthest visible.
        double mid = AimCostPolicy.costDeg(1, RANGE * 0.6, RANGE, DEG_PER_TICK);
        double edge = AimCostPolicy.costDeg(1, RANGE, RANGE, DEG_PER_TICK);
        assertTrue(mid < edge, "mid-reach beats the edge");
        double comfortable = AimCostPolicy.costDeg(1, AimCostPolicy.workingRadius(RANGE),
            RANGE, DEG_PER_TICK);
        assertTrue(comfortable <= mid, "and the working radius beats mid-reach");
    }

    @Test
    @DisplayName("the edge of the reach is priced at exactly one wasted tick")
    void overreachIsOneTick() {
        assertEquals(0.0, AimCostPolicy.overreachDeg(RANGE * 0.5, RANGE, DEG_PER_TICK), 1e-9,
            "nothing inside the working radius pays it");
        assertEquals(0.0, AimCostPolicy.overreachDeg(AimCostPolicy.workingRadius(RANGE),
            RANGE, DEG_PER_TICK), 1e-9, "nor the working radius itself");
        assertEquals(DEG_PER_TICK, AimCostPolicy.overreachDeg(RANGE, RANGE, DEG_PER_TICK), 1e-9,
            "the edge pays a whole one");
        assertEquals(DEG_PER_TICK / 2, AimCostPolicy.overreachDeg(
            (AimCostPolicy.workingRadius(RANGE) + RANGE) / 2, RANGE, DEG_PER_TICK), 1e-9,
            "and it ramps between");
    }

    @Test
    @DisplayName("the cheapest radius is the working one, not contact and not the edge")
    void theCurveIsAUWithItsFloorAtTheWorkingRadius() {
        double best = AimCostPolicy.costDeg(1, AimCostPolicy.workingRadius(RANGE),
            RANGE, DEG_PER_TICK);
        for (double d : new double[]{0.0, 0.5, 1.0, 2.0, 3.0, RANGE}) {
            assertTrue(best <= AimCostPolicy.costDeg(1, d, RANGE, DEG_PER_TICK) + 1e-9,
                "beaten at " + d);
        }
    }

    @Test
    @DisplayName("the working radius is the last tenth of the reach")
    void workingRadiusIsJustInsideTheEdge() {
        assertEquals(4.05, AimCostPolicy.workingRadius(4.5), 1e-9);
        assertEquals(2.7, AimCostPolicy.workingRadius(3.0), 1e-9);
    }

    @Test
    @DisplayName("the floor is the higher of the tool and the head, not their sum")
    void floorIsTheHigherOfTheTwo() {
        // Grind-limited: two ticks of shears dwarf a third of a tick of turn.
        assertEquals(2.0, AimCostPolicy.floorTicksPerBlock(2, 3.0, DEG_PER_TICK), 1e-9);
        // Head-limited: a one-shot block that fills more of the screen than the head can
        // cross in a tick cannot be reached once a tick, whatever the tool says.
        assertEquals(90.0 / DEG_PER_TICK,
            AimCostPolicy.floorTicksPerBlock(1, 0.0, DEG_PER_TICK), 1e-9);
    }

    @Test
    @DisplayName("the head's rate is max-turn-speed's, not sweep-speed's")
    void maxTurnSpeedGovernsTheHead() {
        // 900 is what sweep-speed is set to and 320 what max-turn-speed caps it at.
        assertTrue(AimCostPolicy.headDegPerTick(900, 320) < AimCostPolicy.headDegPerTick(900, 900));
        assertEquals(AimCostPolicy.headDegPerTick(320, 900), AimCostPolicy.headDegPerTick(900, 320),
            1e-9, "the lower of the two is the one the head obeys");
    }

    @Test
    @DisplayName("a bell delivers two thirds of its peak, so that is what the rate is worth")
    void aBellIsNotItsPeak() {
        assertEquals(320 * 2.0 / Math.PI / 20.0, AimCostPolicy.headDegPerTick(900, 320), 1e-9);
    }

    @Test
    @DisplayName("no cap set means the sweep speed stands")
    void noCapMeansNoCap() {
        assertEquals(AimCostPolicy.headDegPerTick(900, 0), AimCostPolicy.headDegPerTick(900, 900),
            1e-9);
        assertEquals(AimCostPolicy.headDegPerTick(900, -1), AimCostPolicy.headDegPerTick(900, 900),
            1e-9);
    }

    @Test
    @DisplayName("the wool mine's real ceiling is the head's, and it is nine BPS, not twenty")
    void theHeadIsTheCeilingNotTheBreak() {
        // 2026-08-31, 313 windows after BreakGrantWatch landed: sweep-speed 900,
        // max-turn-speed 320, mean stand-off 2.61, head measured at 205 deg/s.
        double degPerTick = AimCostPolicy.headDegPerTick(900, 320);
        assertEquals(205.0, degPerTick * 20.0, 2.0, "the model IS the measurement");

        // The break itself is one tick — the server takes it off the start packet — so
        // every remaining tick is head travel.
        double ceiling = 20.0 / AimCostPolicy.floorTicksPerBlock(1, 2.11, degPerTick);
        assertEquals(9.4, ceiling, 0.2);
        assertTrue(6.56 <= ceiling, "the session ran at 6.56 BPS, under its own head");
    }

    @Test
    @DisplayName("twenty BPS at arm's length is a max-turn-speed of about seven hundred")
    void whatTwentyBpsCosts() {
        double hop = AimCostPolicy.hopDeg(2.11);
        double needed = hop * 20.0;
        assertEquals(434.0, needed, 2.0, "deg/s the head must sustain for a block a tick");
        assertTrue(AimCostPolicy.headDegPerTick(900, 320) * 20.0 < needed,
            "320 cannot do it");
        assertTrue(AimCostPolicy.headDegPerTick(900, 700) * 20.0 >= needed,
            "700 can");
    }

    @Test
    @DisplayName("both measured mines land under their own ceiling, neither above it")
    void floorBracketsWhatWasActuallyMeasured() {
        // A ceiling a measurement has already beaten is not a ceiling. These are the two
        // mines on record, and the model has to leave room for both.
        double woolCeiling = 20.0 / AimCostPolicy.floorTicksPerBlock(2, 3.09, 900.0 / 20.0);
        assertEquals(10.0, woolCeiling, 1e-9);
        assertTrue(8.72 <= woolCeiling, "the best wool band ran at 8.72 BPS");

        double bushCeiling = 20.0 / AimCostPolicy.floorTicksPerBlock(1, 2.0, 900.0 / 20.0);
        assertEquals(20.0, bushCeiling, 1e-9);
        assertTrue(19.7 <= bushCeiling, "rose_bush ran at 19.7 BPS");
    }

    @Test
    @DisplayName("twenty BPS needs a one-shot block AND a head that can cross one per tick")
    void twentyBpsNeedsBoth() {
        assertEquals(1.0, AimCostPolicy.floorTicksPerBlock(1, 2.0, DEG_PER_TICK), 1e-9,
            "one-shot with room to swing");
        assertTrue(AimCostPolicy.floorTicksPerBlock(1, 0.5, 25.0) > 1.0,
            "the same block in contact with a slower glide is head-limited");
        assertTrue(AimCostPolicy.floorTicksPerBlock(2, 3.5, DEG_PER_TICK) > 1.0,
            "and no geometry rescues a block the tool grinds");
    }

    @Test
    @DisplayName("a head that cannot turn claims only the tool floor")
    void degenerateHeadSpeedStaysFinite() {
        for (double rate : new double[]{0.0, -5.0}) {
            assertEquals(2.0, AimCostPolicy.floorTicksPerBlock(2, 2.0, rate), 1e-9,
                "rate " + rate);
        }
    }

    @Test
    @DisplayName("a range too small to have an inside is still ordered, not divided by zero")
    void degenerateRangeStaysFinite() {
        for (double range : new double[]{0.0, -1.0, 0.001}) {
            double c = AimCostPolicy.costDeg(1, 1.0, range, DEG_PER_TICK);
            assertTrue(Double.isFinite(c), "range " + range);
        }
    }

    // --- the drift budget against the ceiling ------------------------------

    /**
     * The number this pair replaces: the design first shipped on the claim that the head
     * travels 25 deg/tick at the shipped {@code sweep-speed} of 500 deg/s, computed as
     * {@code 500/20} — no cap, no stroke shape. That is not what the code computes.
     * {@code TargetSelector#sweepDegPerTick} feeds {@link AimCostPolicy#headDegPerTick},
     * which caps the cruise at {@code max-turn-speed} (320 shipped) and prices a stroke as a
     * BELL, not a step, delivering only {@code 2/pi} of the peak — {@code min(500, 320) *
     * (2/pi) / 20} is about 10.2 deg/tick, not 25. Both tests below derive the rate from
     * {@link AimCostPolicy#headDegPerTick} at the real shipped settings rather than a
     * literal, so a change to either default fails them loudly instead of quietly going
     * stale the way the 25 did.
     */
    @Test
    void at_the_shipped_defaults_the_hop_alone_already_exceeds_the_heads_reach() {
        double degPerTick = AimCostPolicy.headDegPerTick(500.0, 320.0);
        double hop = AimCostPolicy.hopDeg(3.0);

        assertTrue(hop > degPerTick,
            "hop " + hop + " no longer exceeds the head's " + degPerTick
                + " deg/tick per tick -- the free-headroom design may be back on the table");

        assertTrue(AimCostPolicy.floorTicksPerBlock(1, 3.0, degPerTick) > 1.0,
            "the head should already be the binding term at the working stand-off, before "
                + "any drift is added");
    }

    @Test
    void the_shipped_drift_default_adds_nothing_to_the_ceiling() {
        // True precisely because DEFAULT_BIAS_DEG is 0: there is no free band at the
        // shipped defaults (see the previous test), so any positive default would have
        // spent real throughput rather than costing nothing.
        double degPerTick = AimCostPolicy.headDegPerTick(500.0, 320.0);
        double hop = AimCostPolicy.hopDeg(3.0);
        double undrifted = AimCostPolicy.floorTicksPerBlock(1, 3.0, degPerTick);
        double withShippedDrift = Math.max(1.0, (hop + DriftField.DEFAULT_BIAS_DEG) / degPerTick);

        assertEquals(0.0, DriftField.DEFAULT_BIAS_DEG, 0.0,
            "this test only holds because the shipped default is zero");
        assertEquals(undrifted, withShippedDrift, 1e-9,
            "the shipped drift-bias default changed the ceiling");
    }
}
