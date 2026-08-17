package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * Pins the {@code why nr[...]} vocabulary and, above all, its ORDER — which has to match
 * {@code TargetSelector#findBestReachableBlock}'s, or the census names a guard that never
 * fired. See {@link ReachVetoPolicy} for the measurement that made this class necessary.
 */
class ReachVetoPolicyTest {

    /** Nothing refuses the block. */
    private static String veto() {
        return ReachVetoPolicy.veto(false, false, false, false, false, false, false, false);
    }

    @Test
    @DisplayName("a block nothing refuses reports no veto")
    void acceptedBlockReportsNone() {
        assertEquals(ReachVetoPolicy.NONE, veto());
    }

    @Test
    @DisplayName("each filter names itself when it is the only one firing")
    void eachFilterNamesItself() {
        assertEquals(ReachVetoPolicy.STUCK,
            ReachVetoPolicy.veto(true, false, false, false, false, false, false, false));
        assertEquals(ReachVetoPolicy.RANGE,
            ReachVetoPolicy.veto(false, true, false, false, false, false, false, false));
        assertEquals(ReachVetoPolicy.DESCEND,
            ReachVetoPolicy.veto(false, false, true, false, false, false, false, false));
        assertEquals(ReachVetoPolicy.AIR,
            ReachVetoPolicy.veto(false, false, false, true, false, false, false, false));
        assertEquals(ReachVetoPolicy.UNBREAKABLE,
            ReachVetoPolicy.veto(false, false, false, false, true, false, false, false));
        assertEquals(ReachVetoPolicy.AIRBORNE,
            ReachVetoPolicy.veto(false, false, false, false, false, true, false, false));
        assertEquals(ReachVetoPolicy.ACCESS,
            ReachVetoPolicy.veto(false, false, false, false, false, false, true, false));
        assertEquals(ReachVetoPolicy.AIM,
            ReachVetoPolicy.veto(false, false, false, false, false, false, false, true));
    }

    @Test
    @DisplayName("the airborne ban is REPORTED — the whole reason this class exists")
    void airborneBanIsVisible() {
        // 2026-08-08: `findBestReachableBlock` drops every block whose break delta is under
        // a full tick while the body is off the ground, and the census mirror had no such
        // test, so 68 % of probes came back `-`. A block that is otherwise perfect must now
        // say so out loud.
        assertEquals(ReachVetoPolicy.AIRBORNE,
            ReachVetoPolicy.veto(false, false, false, false, false, true, false, false));
        // ...and it must not be silently swallowed into the catch-all it used to hide in.
        assertNotEquals(ReachVetoPolicy.NONE,
            ReachVetoPolicy.veto(false, false, false, false, false, true, false, false));
    }

    @Test
    @DisplayName("the order matches the selector's: cheap world tests outrank the eye ray")
    void orderMatchesTheSelector() {
        // findBestReachableBlock tests range before it ever touches the block state, and the
        // eye ray (`aim`) is dead last because it is the only expensive one. A census that
        // reported `aim` for a block that was simply out of range would send the next
        // session hunting geometry — which is exactly the round this class was born from.
        assertEquals(ReachVetoPolicy.RANGE,
            ReachVetoPolicy.veto(false, true, true, true, true, true, true, true));
        assertEquals(ReachVetoPolicy.AIR,
            ReachVetoPolicy.veto(false, false, false, true, true, true, true, true));
        assertEquals(ReachVetoPolicy.AIRBORNE,
            ReachVetoPolicy.veto(false, false, false, false, false, true, true, true));
        assertEquals(ReachVetoPolicy.ACCESS,
            ReachVetoPolicy.veto(false, false, false, false, false, false, true, true));
    }

    @Test
    @DisplayName("stuck outranks everything, as it does in the selector's loop")
    void stuckOutranksEverything() {
        assertEquals(ReachVetoPolicy.STUCK,
            ReachVetoPolicy.veto(true, true, true, true, true, true, true, true));
    }

    @Test
    @DisplayName("unbreakable outranks the airborne ban")
    void unbreakableOutranksAirborne() {
        // The frame of the reported mine is barriers and note blocks. Calling those `airb`
        // during a hop would blame the hop for mass that can never be mined at all.
        assertEquals(ReachVetoPolicy.UNBREAKABLE,
            ReachVetoPolicy.veto(false, false, false, false, true, true, false, false));
    }

    @Test
    @DisplayName("every word is distinct — a shared label is a guard that cannot be eliminated")
    void everyWordIsDistinct() {
        String[] words = {ReachVetoPolicy.STUCK, ReachVetoPolicy.RANGE, ReachVetoPolicy.DESCEND,
            ReachVetoPolicy.AIR, ReachVetoPolicy.UNBREAKABLE, ReachVetoPolicy.AIRBORNE,
            ReachVetoPolicy.ACCESS, ReachVetoPolicy.AIM, ReachVetoPolicy.NONE};
        for (int i = 0; i < words.length; i++) {
            for (int j = i + 1; j < words.length; j++) {
                assertNotEquals(words[i], words[j],
                    "two filters share the label \"" + words[i] + "\"");
            }
        }
    }
}
