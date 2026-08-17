package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins vanilla's post-break window and the abandoned-break test. Every constant here
 * mirrors a branch read out of 26.2 {@code MultiPlayerGameMode} bytecode — see
 * {@link BreakDelayPolicy} for the citations.
 */
class BreakDelayPolicyTest {

    @Test
    @DisplayName("the window is five ticks, the constant vanilla stamps")
    void windowIsFiveTicks() {
        // continueDestroyBlock: destroyProgress >= 1 -> destroyBlock(pos); destroyDelay = 5.
        assertEquals(5, BreakDelayPolicy.POST_BREAK_TICKS);
    }

    @Test
    @DisplayName("cooling is exactly destroyDelay > 0")
    void coolingIsTheFieldBeingPositive() {
        assertFalse(BreakDelayPolicy.cooling(0), "no window open");
        assertTrue(BreakDelayPolicy.cooling(1), "the last tick of the window is still the window");
        assertTrue(BreakDelayPolicy.cooling(BreakDelayPolicy.POST_BREAK_TICKS));
    }

    @Test
    @DisplayName("the gate may hold exactly while nothing can break")
    void gateMayHoldTracksCooling() {
        // The two are one fact stated twice on purpose — "nothing can break" is the
        // observation, "holding the key is therefore harmless" is the licence — and the
        // licence must never outlive the observation. A drift between them would hold the
        // attack key into a protected block on a tick vanilla WOULD act on.
        for (int delay : new int[]{0, 1, 3, 5, 12}) {
            assertEquals(BreakDelayPolicy.cooling(delay), BreakDelayPolicy.gateMayHold(delay),
                "licence and observation disagree at destroyDelay=" + delay);
        }
    }

    @Test
    @DisplayName("a break is abandoned only when the block is still standing")
    void abandonedNeedsTheBlockToSurvive() {
        // Vanilla zeroes destroyProgress on a finished break and on an abort alike, so the
        // block still being there is the only thing that tells the two apart.
        assertTrue(BreakDelayPolicy.abandoned(0.8f, true, false), "progress dropped, block stands");
        assertFalse(BreakDelayPolicy.abandoned(0.8f, false, false), "the block broke — that is a win");
        assertFalse(BreakDelayPolicy.abandoned(0.8f, true, true), "still grinding the same block");
        assertFalse(BreakDelayPolicy.abandoned(0f, true, false), "nothing was paid, nothing is lost");
    }

    @Test
    @DisplayName("lost work is counted in blocks, which is what destroyProgress already is")
    void lostWorkIsTheProgressFraction() {
        assertEquals(0.75f, BreakDelayPolicy.lostWork(0.75f), 1e-6);
        // Ticks would need the block's own break time, and that varies across a face; the
        // fraction sums directly into "blocks' worth of grinding thrown away".
        assertEquals(0f, BreakDelayPolicy.lostWork(0f), 1e-6);
        assertEquals(0f, BreakDelayPolicy.lostWork(-1f), 1e-6, "never a negative credit");
    }
}
