package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * How long a NAMED break must stand off after vanilla grinds a block out.
 *
 * <p>{@code PositionBreaker} sends {@code START_DESTROY_BLOCK} through
 * {@code MultiPlayerGameMode.startDestroyBlock}, which never reads {@code destroyDelay} —
 * that is the fact the whole named-break design rests on. It is also a hole: Grim's
 * {@code FastBreak} is armed in a stock install and measures
 * {@code System.currentTimeMillis() - lastFinishBreak} at every START, where
 * {@code lastFinishBreak} is stamped only by a FINISHED_DIGGING. A one-shot break emits no
 * finish, so the whole one-shot stream is invisible to it — but the first named START after
 * a GRIND is measured against that grind, and vanilla's own five-tick {@code destroyDelay}
 * is the only thing that has ever kept that gap legal.
 *
 * <p>Grim's arithmetic, from {@code checks/impl/breaking/FastBreak.java}:
 *
 * <pre>
 *   if (breakDelay &gt;= 275) blockDelayBalance *= 0.9;
 *   else                    blockDelayBalance += 300 - breakDelay;
 *   if (blockDelayBalance &gt; 1000) flag();
 * </pre>
 *
 * <p>Below 275 ms the balance only ever grows, so consecutive grinds accumulate: simulated
 * against the ported check, a named break one tick after each grind finish flags on the
 * sixth, and even a four-tick stand-off flags on the twenty-second. Six ticks — 300 ms, what
 * vanilla itself spends — is the only value that decays forever.
 */
class FastBreakCooldownPolicyTest {

    @Test
    void a_rising_destroy_delay_is_the_grind_finishing() {
        assertTrue(FastBreakCooldownPolicy.grindFinished(0, 5));
    }

    @Test
    void the_countdown_itself_is_not_a_finish() {
        assertFalse(FastBreakCooldownPolicy.grindFinished(5, 4));
        assertFalse(FastBreakCooldownPolicy.grindFinished(1, 0));
    }

    @Test
    void a_delay_that_does_not_move_is_not_a_finish() {
        assertFalse(FastBreakCooldownPolicy.grindFinished(0, 0));
        assertFalse(FastBreakCooldownPolicy.grindFinished(3, 3));
    }

    @Test
    void nothing_ground_yet_is_not_cooling() {
        // Long.MIN_VALUE as an epoch would overflow a subtraction; it must be a special case.
        assertFalse(FastBreakCooldownPolicy.cooling(0L, FastBreakCooldownPolicy.NEVER));
        assertFalse(FastBreakCooldownPolicy.cooling(Long.MAX_VALUE, FastBreakCooldownPolicy.NEVER));
    }

    @Test
    void the_tick_of_the_finish_is_cooling() {
        assertTrue(FastBreakCooldownPolicy.cooling(1_000L, 1_000L));
    }

    @Test
    void one_millisecond_short_of_vanillas_own_gap_is_still_cooling() {
        assertTrue(FastBreakCooldownPolicy.cooling(1_299L, 1_000L));
    }

    @Test
    void vanillas_own_six_ticks_clear_the_gate() {
        assertFalse(FastBreakCooldownPolicy.cooling(1_300L, 1_000L));
        assertFalse(FastBreakCooldownPolicy.cooling(9_000L, 1_000L));
    }

    @Test
    void the_gap_clears_grims_threshold_with_the_margin_vanilla_has() {
        // 275 is where the balance starts decaying; vanilla spends 300 and so do we, which
        // makes the named break indistinguishable from the crosshair one it stands in for.
        assertTrue(FastBreakCooldownPolicy.MIN_GAP_MS >= 275L,
            "below Grim's decay threshold the balance only ever grows");
        assertTrue(FastBreakCooldownPolicy.MIN_GAP_MS == 300L,
            "vanilla's five-tick destroyDelay plus the finish tick is exactly 300 ms");
    }

    @Test
    void a_clock_that_has_not_moved_since_the_finish_never_reads_as_clear() {
        // MinerClock is monotonic, so this is the only ordering that can occur; it must not
        // wrap into "long ago" through a negative difference.
        assertTrue(FastBreakCooldownPolicy.cooling(500L, 1_000L));
    }
}
