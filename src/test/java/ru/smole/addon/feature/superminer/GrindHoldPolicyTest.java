package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the tremor hold: the head steadies exactly while a break is paid for, and nowhere else.
 * The measurement behind the rule is in {@link GrindHoldPolicy}.
 */
class GrindHoldPolicyTest {

    @Test
    @DisplayName("a one-shot mine is untouched — nothing commits, so nothing is held")
    void oneShotMineKeepsTheFullTremor() {
        // AimCommitPolicy.commits is false for a crossable full cube, which is every block on
        // the mine the ~20 BPS lawnmower was measured on. The excursion there is not merely
        // harmless, it is profitable: a grazed neighbour is a broken neighbour.
        assertEquals(1f, GrindHoldPolicy.tremorScale(1f, false, 0.9f), 1e-6);
        assertEquals(0.4f, GrindHoldPolicy.tremorScale(0.4f, false, 0.5f), 1e-6);
    }

    @Test
    @DisplayName("travel and the post-break window keep the full tremor")
    void nothingPaidForMeansNothingToProtect() {
        // Zero progress is the head on its way to the block, or vanilla's five-tick window
        // running down after a break — the ticks an observer mostly sees, and the ticks where
        // an excursion cannot cost anything. See BreakDelayPolicy.
        assertEquals(1f, GrindHoldPolicy.tremorScale(1f, true, 0f), 1e-6);
    }

    @Test
    @DisplayName("progress on a committed target steadies the head")
    void paidForBreakHoldsTheHead() {
        assertEquals(GrindHoldPolicy.HELD_TREMOR_SCALE,
            GrindHoldPolicy.tremorScale(1f, true, 0.05f), 1e-6);
        assertEquals(GrindHoldPolicy.HELD_TREMOR_SCALE,
            GrindHoldPolicy.tremorScale(1f, true, 0.95f), 1e-6);
    }

    @Test
    @DisplayName("the size limit is never widened, only narrowed")
    void neverWidensTheSubCubeScale() {
        // A skull's allowance is the tighter claim and stays the tighter claim: this rule
        // exists to stop the crosshair leaving the block, so it may only ever hold it closer.
        float skull = 0.08f;
        assertEquals(skull, GrindHoldPolicy.tremorScale(skull, true, 0.5f), 1e-6);
        assertTrue(skull < GrindHoldPolicy.HELD_TREMOR_SCALE, "the fixture must be the tighter one");
    }

    @Test
    @DisplayName("the held excursion cannot reach a block boundary at the rim of reach")
    void heldExcursionFitsInsideAFullCubeAtReach() {
        // A full cube at 4.5 blocks subtends atan(0.5/4.5) = 6.34 degrees of half-width — the
        // narrowest a full block ever gets — and the held excursion has to sit well inside it,
        // or the rule buys nothing at the distance it is hardest.
        double held = ru.smole.addon.feature.superminer.SubCubeAimPolicy.halfAngleDeg(0.5, 4.5);
        double excursion = 3.6 * GrindHoldPolicy.HELD_TREMOR_SCALE;
        assertTrue(excursion < held / 4.0,
            "held excursion " + excursion + " deg is not comfortably inside " + held + " deg");
    }

    @Test
    void arrivingOnTheCommittedBlockIsAlreadyReasonToHold() {
        // The chicken-and-egg: on the tick the head lands, nothing is paid for yet, so
        // gating the still on progress applies the full 3.6-degree excursion at exactly
        // the moment vanilla is trying to open the break. One crossing of the boundary and
        // the target is back at zero, and it arrives at the next tick in the same state.
        assertEquals(GrindHoldPolicy.HELD_TREMOR_SCALE,
            GrindHoldPolicy.tremorScale(1f, true, 0f, true), 1e-6);
    }

    @Test
    void aCrosshairElsewhereOnACommittedTargetKeepsTheFullTremor() {
        // Travel. The head is on its way to a block it must grind and has not got there;
        // the excursion costs nothing and is most of what an observer sees.
        assertEquals(1f, GrindHoldPolicy.tremorScale(1f, true, 0f, false), 1e-6);
    }

    @Test
    void arrivalNeverMattersOnABlockTheGlideCanCross() {
        // commits is false for every one-shot full cube, and the tuned lawnmower keeps its
        // whole excursion — on that mine a grazed neighbour is a broken neighbour.
        assertEquals(1f, GrindHoldPolicy.tremorScale(1f, false, 0f, true), 1e-6);
    }

    @Test
    void theOldThreeArgumentFormStillGatesOnProgressAlone() {
        assertEquals(1f, GrindHoldPolicy.tremorScale(1f, true, 0f), 1e-6);
        assertEquals(GrindHoldPolicy.HELD_TREMOR_SCALE,
            GrindHoldPolicy.tremorScale(1f, true, 0.1f), 1e-6);
    }
}
