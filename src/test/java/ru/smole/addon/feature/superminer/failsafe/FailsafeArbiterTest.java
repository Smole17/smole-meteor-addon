package ru.smole.addon.feature.superminer.failsafe;

import java.util.Random;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The arbiter is what turns "a packet looked odd" into "act now", and every one of
 * these properties exists because the naive version of that is dangerous:
 * reacting instantly is a tell, reacting three times to one event is a tell, and
 * reacting to a reverted anomaly is the bait working.
 */
class FailsafeArbiterTest {

    private static final long BASE = 2000L;
    private static final long JITTER = 500L;

    /** Fixed seed: the jitter must be exercised, but the tests must not flake. */
    private static FailsafeArbiter arbiter() {
        return new FailsafeArbiter(new Random(42));
    }

    @Test
    void nothing_commits_before_the_window_elapses() {
        FailsafeArbiter a = arbiter();
        a.suspect(FailsafeType.TELEPORT, 0L, BASE, JITTER);
        assertNull(a.poll(0L), "committed on the same tick it was suspected");
        assertNull(a.poll(BASE - 1), "committed before the base delay");
        assertTrue(a.pending(BASE - 1), "and it should report itself as pending meanwhile");
    }

    @Test
    void it_commits_once_the_window_has_elapsed_and_only_once() {
        FailsafeArbiter a = arbiter();
        a.suspect(FailsafeType.TELEPORT, 0L, BASE, JITTER);
        assertEquals(FailsafeType.TELEPORT, a.poll(BASE + JITTER));
        assertNull(a.poll(BASE + JITTER + 1), "a commit must not repeat every tick");
        assertFalse(a.pending(BASE + JITTER + 1));
    }

    @Test
    void several_symptoms_of_one_event_collapse_into_a_single_commit() {
        // A staff check arrives as a forced rotation AND a teleport. Reacting twice
        // would be twice as visible as reacting once.
        FailsafeArbiter a = arbiter();
        a.suspect(FailsafeType.TELEPORT, 0L, BASE, JITTER);
        a.suspect(FailsafeType.FORCED_ROTATION, 30L, BASE, JITTER);
        a.suspect(FailsafeType.PLAYER_NEARBY, 60L, BASE, JITTER);

        FailsafeType committed = a.poll(BASE + JITTER);
        assertEquals(FailsafeType.FORCED_ROTATION, committed, "lowest priority number wins");
        assertNull(a.poll(BASE + JITTER + 1), "the rest were absorbed, not queued behind it");
    }

    @Test
    void a_later_suspicion_does_not_postpone_the_window() {
        // Otherwise a symptom repeating every tick would push the reaction out
        // forever and the failsafe would never fire at all.
        FailsafeArbiter a = arbiter();
        a.suspect(FailsafeType.TELEPORT, 0L, BASE, JITTER);
        for (long t = 0; t < BASE * 3; t += 50) {
            a.suspect(FailsafeType.FORCED_ROTATION, t, BASE, JITTER);
        }
        assertNotNull(a.poll(BASE + JITTER), "the window is armed once, by the first suspicion");
    }

    @Test
    void withdrawing_the_only_suspicion_cancels_the_reaction_entirely() {
        // The bait: an admin rotates you and rotates you straight back. The probe
        // withdraws inside the window and nothing should ever have happened.
        FailsafeArbiter a = arbiter();
        a.suspect(FailsafeType.FORCED_ROTATION, 0L, BASE, JITTER);
        a.withdraw(FailsafeType.FORCED_ROTATION);
        assertFalse(a.pending(100L));
        assertNull(a.poll(BASE + JITTER + 1000));
    }

    @Test
    void withdrawing_one_of_several_leaves_the_others_armed() {
        FailsafeArbiter a = arbiter();
        a.suspect(FailsafeType.FORCED_ROTATION, 0L, BASE, JITTER);
        a.suspect(FailsafeType.TELEPORT, 0L, BASE, JITTER);
        a.withdraw(FailsafeType.FORCED_ROTATION);
        assertEquals(FailsafeType.TELEPORT, a.poll(BASE + JITTER),
            "the teleport still stood on its own");
    }

    @Test
    void withdrawing_after_the_commit_changes_nothing() {
        FailsafeArbiter a = arbiter();
        a.suspect(FailsafeType.TELEPORT, 0L, BASE, JITTER);
        assertEquals(FailsafeType.TELEPORT, a.poll(BASE + JITTER));
        a.withdraw(FailsafeType.TELEPORT);
        assertNull(a.poll(BASE + JITTER + 1), "already acted on; nothing to take back");
    }

    @Test
    void the_commit_latency_is_randomised_within_the_configured_band() {
        // A constant reaction latency is measurable, and a measurable constant is a
        // signature. Sample the delay by finding the first instant each run commits.
        boolean sawDifferentDelays = false;
        long firstDelay = -1;
        for (int seed = 0; seed < 25; seed++) {
            FailsafeArbiter a = new FailsafeArbiter(new Random(seed));
            a.suspect(FailsafeType.TELEPORT, 0L, BASE, JITTER);
            long delay = -1;
            for (long t = 0; t <= BASE + JITTER; t++) {
                if (a.poll(t) != null) { delay = t; break; }
            }
            assertTrue(delay >= BASE, "delay " + delay + " undercuts the base " + BASE);
            assertTrue(delay <= BASE + JITTER, "delay " + delay + " exceeds base+jitter");
            if (firstDelay < 0) firstDelay = delay;
            else if (delay != firstDelay) sawDifferentDelays = true;
        }
        assertTrue(sawDifferentDelays, "the delay never varied — the jitter is not wired up");
    }

    @Test
    void zero_jitter_is_allowed_and_gives_the_base_delay_exactly() {
        FailsafeArbiter a = arbiter();
        a.suspect(FailsafeType.TELEPORT, 0L, BASE, 0L);
        assertNull(a.poll(BASE - 1));
        assertEquals(FailsafeType.TELEPORT, a.poll(BASE));
    }

    @Test
    void reset_clears_everything() {
        FailsafeArbiter a = arbiter();
        a.suspect(FailsafeType.TELEPORT, 0L, BASE, JITTER);
        a.reset();
        assertFalse(a.pending(0L));
        assertNull(a.poll(BASE + JITTER + 1));
    }

    @Test
    void a_server_opened_screen_outranks_a_forced_rotation() {
        // A menu opened on you has no benign reading; a rotation might still be a
        // resync. Report the cause with the narrower explanation.
        FailsafeArbiter a = arbiter();
        a.suspect(FailsafeType.FORCED_ROTATION, 0L, BASE, JITTER);
        a.suspect(FailsafeType.SERVER_SCREEN, 0L, BASE, JITTER);
        assertEquals(FailsafeType.SERVER_SCREEN, a.poll(BASE + JITTER));
    }

    @Test
    void a_world_change_still_outranks_a_server_screen() {
        FailsafeArbiter a = arbiter();
        a.suspect(FailsafeType.SERVER_SCREEN, 0L, BASE, JITTER);
        a.suspect(FailsafeType.WORLD_CHANGE, 0L, BASE, JITTER);
        assertEquals(FailsafeType.WORLD_CHANGE, a.poll(BASE + JITTER));
    }

    @Test
    void a_chat_mention_loses_to_everything_else() {
        // The loosest signal in the layer. If staff both wrote to you and turned
        // your head, the head is the fact worth reporting.
        for (FailsafeType other : FailsafeType.values()) {
            if (other == FailsafeType.CHAT_MENTION) continue;
            FailsafeArbiter a = arbiter();
            a.suspect(FailsafeType.CHAT_MENTION, 0L, BASE, JITTER);
            a.suspect(other, 0L, BASE, JITTER);
            assertEquals(other, a.poll(BASE + JITTER),
                other + " should outrank a chat mention");
        }
    }

    @Test
    void a_chat_mention_alone_still_commits() {
        FailsafeArbiter a = arbiter();
        a.suspect(FailsafeType.CHAT_MENTION, 0L, BASE, JITTER);
        assertEquals(FailsafeType.CHAT_MENTION, a.poll(BASE + JITTER));
    }

    // =========================================================================
    // peek — what the freeze needs to know before the window is up
    // =========================================================================

    @Test
    void nothing_suspected_peeks_as_nothing() {
        assertNull(arbiter().peek());
    }

    @Test
    void peek_names_the_pending_type_before_the_window_elapses() {
        // The whole point: while a suspicion is merely pending the caller freezes
        // movement, and with per-detector reactions it cannot decide whether to
        // freeze without knowing WHICH detector is waiting. poll() answers that
        // only after the window is up, which is too late to be of any use here.
        FailsafeArbiter a = arbiter();
        a.suspect(FailsafeType.TELEPORT, 0L, BASE, JITTER);
        assertEquals(FailsafeType.TELEPORT, a.peek());
    }

    @Test
    void peek_names_the_same_type_poll_would_commit() {
        FailsafeArbiter a = arbiter();
        a.suspect(FailsafeType.CHAT_MENTION, 0L, BASE, JITTER);
        a.suspect(FailsafeType.WORLD_CHANGE, 0L, BASE, JITTER);
        assertEquals(FailsafeType.WORLD_CHANGE, a.peek());
        assertEquals(a.peek(), a.poll(BASE + JITTER));
    }

    @Test
    void peeking_does_not_consume_the_suspicion() {
        FailsafeArbiter a = arbiter();
        a.suspect(FailsafeType.TELEPORT, 0L, BASE, JITTER);
        a.peek();
        a.peek();
        assertTrue(a.pending(BASE - 1), "peek must not disarm the window");
        assertEquals(FailsafeType.TELEPORT, a.poll(BASE + JITTER),
            "peek must not swallow the commit");
    }

    @Test
    void a_withdrawn_suspicion_stops_being_peekable() {
        FailsafeArbiter a = arbiter();
        a.suspect(FailsafeType.TELEPORT, 0L, BASE, JITTER);
        a.withdraw(FailsafeType.TELEPORT);
        assertNull(a.peek());
    }

    @Test
    void a_committed_suspicion_stops_being_peekable() {
        FailsafeArbiter a = arbiter();
        a.suspect(FailsafeType.TELEPORT, 0L, BASE, JITTER);
        a.poll(BASE + JITTER);
        assertNull(a.peek(), "the commit already cleared the queue");
    }
}
