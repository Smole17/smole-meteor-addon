package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WalkTargetPolicyTest {

    /** The exact H1 geometry: a near sparse cluster vs a far dense mass. The old
     *  {@code cluster - dist*0.5} scored these -0.58 vs +24.97 (far wins); the
     *  fix must pick the near one. */
    @Test
    void nearSparseBeatsFarDense() {
        double near = WalkTargetPolicy.score(3, 7.16);
        double far = WalkTargetPolicy.score(30, 10.06);
        assertTrue(near > far, "near sparse cluster must outscore far dense mass");
    }

    @Test
    void nearAndDenser_stillWins() {
        double near = WalkTargetPolicy.score(25, 7.16);
        double far = WalkTargetPolicy.score(30, 10.06);
        assertTrue(near > far);
    }

    @Test
    void equalDensity_prefersNearest() {
        assertTrue(WalkTargetPolicy.score(8, 5.0) > WalkTargetPolicy.score(8, 12.0));
    }

    @Test
    void densityCapped_farHugeMassCannotRunAway() {
        // Two masses both at/over the cap count as equally dense, so a 30-block
        // mass 5 blocks farther loses to an 8-block mass — distance decides.
        double nearJustBigEnough = WalkTargetPolicy.score(8, 5.0);
        double farHuge = WalkTargetPolicy.score(30, 10.0);
        assertTrue(nearJustBigEnough > farHuge);
    }

    @Test
    void modestDensityEdge_cannotOverrideLargeDistanceGap() {
        // A slightly denser mass far away must not beat a viable nearer one.
        double near = WalkTargetPolicy.score(4, 4.0);
        double far = WalkTargetPolicy.score(8, 12.0);
        assertTrue(near > far);
    }

    @Test
    void stragglerFloor() {
        assertFalse(WalkTargetPolicy.viable(1));
        assertFalse(WalkTargetPolicy.viable(2));
        assertTrue(WalkTargetPolicy.viable(3));
        assertTrue(WalkTargetPolicy.viable(30));
    }

    @Test
    void closerHugeMassStillWinsWhenItIsAlsoNearest() {
        // Sanity: the fix must not send the miner to a far cluster when the big
        // mass is also the nearest — nearest-first must still pick the near mass.
        double nearBig = WalkTargetPolicy.score(30, 4.0);
        double farSmall = WalkTargetPolicy.score(3, 12.0);
        assertTrue(nearBig > farSmall);
    }
}
