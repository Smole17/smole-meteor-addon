package ru.smole.addon.feature.superminer;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class BreakTimingTest {

    @Test
    void instantEvenInAir_whenGroundDeltaAtLeast5() {
        BreakTiming.Result r = BreakTiming.classify(6f, true);
        assertEquals(BreakTier.INSTANT, r.tier());
        assertEquals(1, r.breakTicks());
    }

    @Test
    void instantEvenInAir_airborneScaledBackToGround() {
        // Airborne actualDelta 6 → deltaGround 30 ≥ 5 → INSTANT; 6 ≥ 1 → 1 tick.
        BreakTiming.Result r = BreakTiming.classify(6f, false);
        assertEquals(BreakTier.INSTANT, r.tier());
        assertEquals(1, r.breakTicks());
    }

    @Test
    void instantGroundOnly_whenGrounded() {
        BreakTiming.Result r = BreakTiming.classify(2f, true);
        assertEquals(BreakTier.INSTANT_GROUND_ONLY, r.tier());
        assertEquals(1, r.breakTicks());
    }

    @Test
    void instantGroundOnly_airborneTakesSeveralTicks() {
        // Same ore airborne: actualDelta 0.4 (ground 2 ÷ 5). deltaGround 2 → INSTANT_GROUND_ONLY.
        // breakTicks = ceil(1 / 0.4) = 3.
        BreakTiming.Result r = BreakTiming.classify(0.4f, false);
        assertEquals(BreakTier.INSTANT_GROUND_ONLY, r.tier());
        assertEquals(3, r.breakTicks());
    }

    @Test
    void multiTick_whenGroundDeltaBelow1() {
        BreakTiming.Result r = BreakTiming.classify(0.1f, true);
        assertEquals(BreakTier.MULTI_TICK, r.tier());
        assertEquals(10, r.breakTicks());
    }

    @Test
    void unbreakableOrNoProgress_isMultiTickMax() {
        BreakTiming.Result r = BreakTiming.classify(0f, true);
        assertEquals(BreakTier.MULTI_TICK, r.tier());
        assertEquals(BreakTiming.MAX_BREAK_TICKS, r.breakTicks());
    }
}
