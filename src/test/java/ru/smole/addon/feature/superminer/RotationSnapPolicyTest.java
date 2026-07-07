package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RotationSnapPolicyTest {

    private static final float THRESHOLD = 18f;

    @Test
    void digDownTinyDelta_snaps() {
        // Block directly below when boring down: ~2-4 deg between consecutive
        // column targets — must snap so the gate never stalls.
        assertTrue(RotationSnapPolicy.shouldSnap(3f, THRESHOLD));
    }

    @Test
    void adjacentVeinBlock_snaps() {
        // A 1 m lateral step at ~3 m reach is ~14-18 deg — the common flat case
        // the fix targets.
        assertTrue(RotationSnapPolicy.shouldSnap(16f, THRESHOLD));
    }

    @Test
    void atThreshold_snaps() {
        assertTrue(RotationSnapPolicy.shouldSnap(THRESHOLD, THRESHOLD));
    }

    @Test
    void largeRepositionTurn_keepsFullEase() {
        // A wide swing to a new face/mass keeps the humanized ease (anti-cheat).
        assertFalse(RotationSnapPolicy.shouldSnap(45f, THRESHOLD));
        assertFalse(RotationSnapPolicy.shouldSnap(90f, THRESHOLD));
    }

    @Test
    void zeroThreshold_disablesSnapping_restoresOldBehaviour() {
        assertFalse(RotationSnapPolicy.shouldSnap(0f, 0f));
        assertFalse(RotationSnapPolicy.shouldSnap(3f, 0f));
        assertFalse(RotationSnapPolicy.shouldSnap(50f, 0f));
    }

    @Test
    void negativeOrNaNDelta_neverSnaps() {
        assertFalse(RotationSnapPolicy.shouldSnap(-1f, THRESHOLD));
        assertFalse(RotationSnapPolicy.shouldSnap(Float.NaN, THRESHOLD));
    }
}
