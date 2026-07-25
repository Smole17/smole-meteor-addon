package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockPriorityPolicyTest {

    /** Default mining range is 4.5, so this is the rangeSq the reach selector passes. */
    private static final double RANGE_SQ = 4.5 * 4.5;

    @Test
    void priorityZero_costsNothing() {
        assertEquals(0f, BlockPriorityPolicy.sweepBias(0, 100));
        assertEquals(0.0, BlockPriorityPolicy.reachBonusSq(0, 100, RANGE_SQ));
    }

    @Test
    void sweepBias_strictlyMoreNegativeAsPriorityRises() {
        float previous = BlockPriorityPolicy.sweepBias(0, 100);
        for (int level = 1; level <= BlockPriorityPolicy.MAX_LEVEL; level++) {
            float current = BlockPriorityPolicy.sweepBias(level, 100);
            assertTrue(current < previous,
                "level " + level + " must cost less than level " + (level - 1));
            previous = current;
        }
    }

    /** The load-bearing ceiling: priority can never justify more than a 90 degree
     *  turn, so a block behind the player cannot win selection on priority alone. */
    @Test
    void sweepBias_cappedAtMaxDeg() {
        assertEquals(-BlockPriorityPolicy.MAX_DEG,
            BlockPriorityPolicy.sweepBias(BlockPriorityPolicy.MAX_LEVEL, 100));
        assertEquals(-90f, BlockPriorityPolicy.sweepBias(BlockPriorityPolicy.MAX_LEVEL, 100));
    }

    @Test
    void sweepBias_scalesLinearlyInStrength() {
        assertEquals(-45f, BlockPriorityPolicy.sweepBias(5, 50));
        assertEquals(-9f, BlockPriorityPolicy.sweepBias(1, 50));
    }

    @Test
    void strengthZero_disablesEverything() {
        for (int level = 0; level <= BlockPriorityPolicy.MAX_LEVEL; level++) {
            assertEquals(0f, BlockPriorityPolicy.sweepBias(level, 0));
            assertEquals(0.0, BlockPriorityPolicy.reachBonusSq(level, 0, RANGE_SQ));
        }
    }

    /** At full strength the top level is worth exactly the whole reach, so it
     *  outranks any lower-priority block anywhere in reach... */
    @Test
    void reachBonus_topLevelWorthWholeReach() {
        assertEquals(RANGE_SQ, BlockPriorityPolicy.reachBonusSq(5, 100, RANGE_SQ));
    }

    /** ...and never more than the reach, so priority cannot pull the selection
     *  outside it. */
    @Test
    void reachBonus_neverExceedsReach() {
        for (int level = 0; level <= BlockPriorityPolicy.MAX_LEVEL; level++) {
            for (int strength = 0; strength <= 100; strength += 10) {
                double bonus = BlockPriorityPolicy.reachBonusSq(level, strength, RANGE_SQ);
                assertTrue(bonus >= 0.0 && bonus <= RANGE_SQ,
                    "bonus " + bonus + " out of [0, " + RANGE_SQ + "] at level "
                        + level + " strength " + strength);
            }
        }
    }

    @Test
    void reachBonus_strictlyRisesWithPriority() {
        double previous = BlockPriorityPolicy.reachBonusSq(0, 100, RANGE_SQ);
        for (int level = 1; level <= BlockPriorityPolicy.MAX_LEVEL; level++) {
            double current = BlockPriorityPolicy.reachBonusSq(level, 100, RANGE_SQ);
            assertTrue(current > previous, "level " + level + " must beat level " + (level - 1));
            previous = current;
        }
    }

    /** A hand-edited config must not be able to inject an unbounded bias. */
    @Test
    void outOfRangeInputsClamp() {
        assertEquals(BlockPriorityPolicy.sweepBias(5, 100), BlockPriorityPolicy.sweepBias(999, 100));
        assertEquals(BlockPriorityPolicy.sweepBias(0, 100), BlockPriorityPolicy.sweepBias(-3, 100));
        assertEquals(BlockPriorityPolicy.sweepBias(5, 100), BlockPriorityPolicy.sweepBias(5, 500));
        assertEquals(0f, BlockPriorityPolicy.sweepBias(5, -20));
        assertEquals(BlockPriorityPolicy.reachBonusSq(5, 100, RANGE_SQ),
            BlockPriorityPolicy.reachBonusSq(999, 100, RANGE_SQ));
    }

    @Test
    void nonPositiveRange_yieldsNoBonus() {
        assertEquals(0.0, BlockPriorityPolicy.reachBonusSq(5, 100, 0.0));
        assertEquals(0.0, BlockPriorityPolicy.reachBonusSq(5, 100, -1.0));
    }
}
