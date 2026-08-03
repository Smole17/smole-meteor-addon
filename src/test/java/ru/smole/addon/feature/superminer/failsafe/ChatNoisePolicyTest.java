package ru.smole.addon.feature.superminer.failsafe;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The rule that stops a single burst of chat lines from closing the noise valve on
 * itself. {@code FailsafeArbiter.suspect} already collapses a burst of symptoms from
 * one cause into one commit; the chat noise valve used to count every mention as its
 * own occurrence, so three lines typed at an obviously-botting client in a few
 * seconds — the canonical staff burst — closed the valve on the third line, at
 * exactly the moment a commit was already queued. Measuring spread instead of raw
 * count fixes that: a burst inside one commit window is one occurrence, while a
 * broadcast repeating every sixty seconds is still one occurrence per broadcast.
 */
class ChatNoisePolicyTest {

    private static final long SPACING = 3500L;

    @Test
    void the_first_suspicion_ever_always_counts() {
        assertTrue(ChatNoisePolicy.countsAsDistinct(ChatNoisePolicy.NEVER, 0L, SPACING));
    }

    @Test
    void a_second_suspicion_inside_the_spacing_does_not_count() {
        // A wrong `>` (instead of `>=`) rule would still reject this — 1200 is well
        // short of the spacing regardless — so this alone does not pin the operator
        // down, but it is the baseline the boundary tests below sit against.
        assertFalse(ChatNoisePolicy.countsAsDistinct(0L, 1200L, SPACING));
    }

    @Test
    void a_second_suspicion_exactly_at_the_spacing_counts() {
        // Pins >= against a >-only rule: at exactly 3500ms since the last counted
        // suspicion, a strict `>` would say "not yet" and this would fail.
        assertTrue(ChatNoisePolicy.countsAsDistinct(0L, SPACING, SPACING));
    }

    @Test
    void a_second_suspicion_beyond_the_spacing_counts() {
        assertTrue(ChatNoisePolicy.countsAsDistinct(0L, 5000L, SPACING));
    }

    @Test
    void a_second_suspicion_one_millisecond_short_of_the_spacing_does_not_count() {
        // Pins the exact boundary from the other side: 3499ms must not count, or the
        // rule has silently become "close enough" rather than the one full commit
        // window the design calls for.
        assertFalse(ChatNoisePolicy.countsAsDistinct(0L, SPACING - 1, SPACING));
    }

    @Test
    void a_long_burst_of_closely_spaced_mentions_counts_as_one() {
        // Simulates the calling convention SuperMinerFailsafe uses: the anchor only
        // moves forward when a suspicion actually counted. A wrong implementation
        // that instead measured against the PREVIOUS suspicion (whether or not it
        // counted) would let the anchor slide forward with the burst and never
        // re-arm — this test pins the anchor to the last COUNTED time, not the last
        // suspicion seen.
        long[] mentions = {0L, 1200L, 2400L, 3000L, 3400L};
        long anchor = ChatNoisePolicy.NEVER;
        int counted = 0;
        for (long at : mentions) {
            if (ChatNoisePolicy.countsAsDistinct(anchor, at, SPACING)) {
                counted++;
                anchor = at;
            }
        }
        assertTrue(counted == 1, "a burst entirely inside one spacing window must count once, counted=" + counted);

        // The burst resumes past the anchor's own window and correctly counts again
        // instead of being suppressed forever by a sliding "last suspicion" reading.
        if (ChatNoisePolicy.countsAsDistinct(anchor, 3600L, SPACING)) counted++;
        assertTrue(counted == 2, "a suspicion past the spacing from the last COUNTED one must count, counted=" + counted);
    }
}
