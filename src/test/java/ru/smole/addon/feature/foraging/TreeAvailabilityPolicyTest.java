package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static ru.smole.addon.feature.foraging.TreeAvailabilityPolicy.NEVER;
import static ru.smole.addon.feature.foraging.TreeAvailabilityPolicy.State;

class TreeAvailabilityPolicyTest {

    private static final long MEMORY = 240_000L;
    private static final long STALL = 120_000L;

    @Test
    void a_tree_with_no_history_is_available() {
        assertEquals(State.AVAILABLE,
            TreeAvailabilityPolicy.state(1_000_000L, NEVER, true, NEVER, NEVER, MEMORY, STALL));
    }

    @Test
    void a_label_seen_just_now_means_regenerating() {
        assertEquals(State.REGENERATING,
            TreeAvailabilityPolicy.state(10_000L, 9_000L, true, NEVER, NEVER, MEMORY, STALL));
    }

    @Test
    void near_the_scan_a_label_gone_for_the_grace_frees_the_tree() {
        long seen = 10_000L;
        assertEquals(State.REGENERATING,
            TreeAvailabilityPolicy.state(seen + TreeAvailabilityPolicy.REGEN_GRACE_MS - 1, seen, true, NEVER, NEVER, MEMORY, STALL));
        assertEquals(State.AVAILABLE,
            TreeAvailabilityPolicy.state(seen + TreeAvailabilityPolicy.REGEN_GRACE_MS, seen, true, NEVER, NEVER, MEMORY, STALL));
    }

    @Test
    void far_from_the_scan_the_memory_holds_the_tree_regenerating() {
        long seen = 10_000L;
        assertEquals(State.REGENERATING,
            TreeAvailabilityPolicy.state(seen + MEMORY - 1, seen, false, NEVER, NEVER, MEMORY, STALL));
        assertEquals(State.AVAILABLE,
            TreeAvailabilityPolicy.state(seen + MEMORY, seen, false, NEVER, NEVER, MEMORY, STALL));
    }

    @Test
    void done_holds_for_the_memory_and_then_frees() {
        long done = 10_000L;
        assertEquals(State.DONE,
            TreeAvailabilityPolicy.state(done + MEMORY - 1, NEVER, true, done, NEVER, MEMORY, STALL));
        assertEquals(State.AVAILABLE,
            TreeAvailabilityPolicy.state(done + MEMORY, NEVER, true, done, NEVER, MEMORY, STALL));
    }

    @Test
    void a_label_outranks_done() {
        assertEquals(State.REGENERATING,
            TreeAvailabilityPolicy.state(10_000L, 9_500L, true, 9_000L, NEVER, MEMORY, STALL));
    }

    @Test
    void stalled_outranks_everything_until_its_exclusion_expires() {
        long stalled = 10_000L;
        assertEquals(State.STALLED,
            TreeAvailabilityPolicy.state(stalled + STALL - 1, stalled + STALL - 2, true, stalled, stalled, MEMORY, STALL));
        assertEquals(State.REGENERATING,
            TreeAvailabilityPolicy.state(stalled + STALL, stalled + STALL - 1, true, stalled, stalled, MEMORY, STALL));
    }
}
