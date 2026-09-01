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
     * What the drift budget is actually spent on, and why it is NOT priced by
     * {@link AimCostPolicy#headDegPerTick}.
     *
     * <p>The budget buys ordinary block-to-block hops across a mining face, and a hop at the
     * working stand-off is 16.3 degrees. Three gates decide the head's rate at that size, and
     * all three were read to settle this:
     *
     * <ul>
     *   <li>{@code SweepRetargetPolicy.MIN_STROKE_DEG = 35} ({@code :43}).
     *       {@code HeadDriver.beginRetarget} ({@code :369}) returns early unless
     *       {@code retargets(strokeDeg)}, so below 35 degrees NO bell profile is opened and
     *       the {@code 2/PI} factor never applies.</li>
     *   <li>{@code MinerStateMachine.SWEEP_MAX_STROKE_DEG = 50} ({@code :30}).
     *       {@code sweepStepSpeed} ({@code :944}) takes
     *       {@code min(sweep-speed, max-turn-speed)} only when the turn EXCEEDS 50; below it
     *       the cruise is {@code sweep-speed}, uncapped — which is what that setting's own
     *       description means by "Not limited by max-turn-speed."</li>
     *   <li>{@code HeadDriver.retargetStep} ({@code :408-411}) with no stroke in flight
     *       returns {@code cruiseDegPerSec * dtSec} — the flat rate, nothing else.</li>
     * </ul>
     *
     * <p>16.26 &lt; 35 &lt; 50, so the head crosses a face hop at {@code sweep-speed / 20} =
     * 25 deg/tick and the free band is 8.7 degrees. {@link AimCostPolicy#headDegPerTick}
     * prices a RETARGET STROKE — a crossing of 35 degrees or more, where the bell and the cap
     * both bite — and returns 10.19 at the same settings. Two drafts of this design got the
     * number wrong: the first asserted 25 with no reason given, the second "corrected" it to
     * 10.19 by reaching for the wrong function. The field data discriminates, and these tests
     * pin the inequalities the band actually rests on rather than a rate.
     */
    @Test
    @DisplayName("a hop across the face is too small to open a retarget stroke")
    void theFaceHopNeverOpensABell() {
        // The inequality the whole free band rests on. If anyone lowers MIN_STROKE_DEG under
        // the hop, every block-to-block step starts easing and the head loses the 2/PI the
        // budget was computed without.
        double hop = AimCostPolicy.hopDeg(3.0);
        assertEquals(16.26, hop, 0.01, "a block one step away at three blocks");
        assertTrue(hop < SweepRetargetPolicy.MIN_STROKE_DEG,
            "hop " + hop + " now reaches MIN_STROKE_DEG " + SweepRetargetPolicy.MIN_STROKE_DEG
                + " -- face hops would open a bell, and the drift budget's arithmetic changes");
        // And still under the cap's own, higher threshold, so the cruise stays sweep-speed's.
        assertTrue(hop < 50.0, "hop " + hop + " now reaches SWEEP_MAX_STROKE_DEG");
    }

    /**
     * The shipped {@code sweep-speed}, mirrored. A pure test cannot reach {@code MinerSettings}
     * — it carries Meteor types — so this literal has to track the {@code .defaultValue(500.0)}
     * beside {@code .name("sweep-speed")} by hand.
     */
    private static final double SHIPPED_SWEEP_SPEED = 500.0;

    @Test
    @DisplayName("the free band at the working stand-off is about nine degrees")
    void theFreeBandIsAboutNineDegrees() {
        double flatDegPerTick = SHIPPED_SWEEP_SPEED / 20.0;
        assertEquals(25.0, flatDegPerTick, 1e-9,
            "sweep-speed's default moved; the free band below is no longer 8.7 degrees");

        double band = flatDegPerTick - AimCostPolicy.hopDeg(3.0);
        assertEquals(8.7, band, 0.05, "degrees of turn free before a hop costs a second tick");

        // Which is the same statement as: the head is NOT the binding term at the working
        // stand-off. A one-shot block there costs one tick, so the ceiling is 20 BPS.
        assertEquals(1.0, AimCostPolicy.floorTicksPerBlock(1, 3.0, flatDegPerTick), 1e-9);
        assertEquals(20.0, 20.0 / AimCostPolicy.floorTicksPerBlock(1, 3.0, flatDegPerTick), 1e-9);

        // The other, looser bound: past this the turn opens a bell and SLOWS the head, which
        // is the cost that actually matters. It is not the binding one at three blocks.
        double bellBand = SweepRetargetPolicy.MIN_STROKE_DEG - AimCostPolicy.hopDeg(3.0);
        assertEquals(18.7, bellBand, 0.05);
        assertTrue(band < bellBand, "the one-tick bound is the binding one at three blocks");
    }

    @Test
    @DisplayName("the shipped drift default sits inside the free band")
    void theShippedDriftDefaultIsInsideTheBand() {
        double band = SHIPPED_SWEEP_SPEED / 20.0 - AimCostPolicy.hopDeg(3.0);
        assertTrue(DriftField.DEFAULT_BIAS_DEG >= 0.0,
            "the bias is one-sided; a negative default would be a discount");
        assertTrue(DriftField.DEFAULT_BIAS_DEG <= band,
            "the shipped drift-bias of " + DriftField.DEFAULT_BIAS_DEG
                + " spends past the " + band + " degree free band and would cost throughput");

        // It ships at 0, so the ceiling is untouched -- not because there is no band, but
        // because the band has never been measured in the field. See DriftField.
        assertEquals(0.0, DriftField.DEFAULT_BIAS_DEG, 0.0);
        double degPerTick = SHIPPED_SWEEP_SPEED / 20.0;
        assertEquals(AimCostPolicy.floorTicksPerBlock(1, 3.0, degPerTick),
            Math.max(1.0, (AimCostPolicy.hopDeg(3.0) + DriftField.DEFAULT_BIAS_DEG) / degPerTick),
            1e-9, "the shipped drift-bias default changed the ceiling");
    }
}
