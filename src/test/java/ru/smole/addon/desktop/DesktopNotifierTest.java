package ru.smole.addon.desktop;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import ru.smole.addon.desktop.DesktopCommand.Os;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DesktopNotifierTest {

    private final List<List<String>> launched = new ArrayList<>();

    private DesktopNotifier notifier(Os os) {
        return new DesktopNotifier(os, launched::add);
    }

    @Test
    void one_commit_launches_one_command_carrying_the_sanitised_body() {
        notifier(Os.MAC).fire("SuperMiner failsafe", "forced\"rotation", 0L);
        assertEquals(1, launched.size());
        assertTrue(launched.get(0).get(2).contains("forcedrotation"),
            "the body reaches the command, minus the quote");
    }

    @Test
    void a_persisting_failsafe_still_only_toasts_once() {
        // FailsafeArbiter.poll clears the queue on commit but arms no cooldown, and under
        // AlertOnly the miner keeps mining — so someone standing on you satisfies
        // ProximityProbe's hold over and over. One staff check, one toast.
        DesktopNotifier n = notifier(Os.MAC);
        n.fire("SuperMiner failsafe", "player nearby", 0L);
        n.fire("SuperMiner failsafe", "player nearby", 5_000L);
        n.fire("SuperMiner failsafe", "player nearby", DesktopNotifier.DEBOUNCE_MS - 1);
        assertEquals(1, launched.size());
    }

    @Test
    void a_second_check_after_the_window_does_toast() {
        DesktopNotifier n = notifier(Os.MAC);
        n.fire("SuperMiner failsafe", "teleport", 0L);
        n.fire("SuperMiner failsafe", "teleport", DesktopNotifier.DEBOUNCE_MS);
        assertEquals(2, launched.size());
    }

    @Test
    void a_suppressed_commit_does_not_extend_its_own_window() {
        // Otherwise a detector firing every tick would hold its own gate shut forever —
        // the same trap AlertDispatcher documents for the per-kind rate limits.
        DesktopNotifier n = notifier(Os.MAC);
        n.fire("SuperMiner failsafe", "teleport", 0L);
        for (long t = 1_000L; t < DesktopNotifier.DEBOUNCE_MS; t += 1_000L) {
            n.fire("SuperMiner failsafe", "teleport", t);
        }
        n.fire("SuperMiner failsafe", "teleport", DesktopNotifier.DEBOUNCE_MS);
        assertEquals(2, launched.size(), "the window must run from the last LAUNCH");
    }

    @Test
    void reset_reopens_the_window_so_a_fresh_session_is_never_silenced() {
        DesktopNotifier n = notifier(Os.MAC);
        n.fire("SuperMiner failsafe", "teleport", 0L);
        n.reset();
        n.fire("SuperMiner failsafe", "teleport", 1L);
        assertEquals(2, launched.size());
    }

    @Test
    void an_unsupported_platform_launches_nothing() {
        notifier(Os.UNKNOWN).fire("SuperMiner failsafe", "teleport", 0L);
        assertTrue(launched.isEmpty());
    }
}
