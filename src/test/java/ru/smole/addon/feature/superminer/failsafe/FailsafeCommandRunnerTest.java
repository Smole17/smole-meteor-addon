package ru.smole.addon.feature.superminer.failsafe;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.superminer.failsafe.FailsafeCommandRunner.Status;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FailsafeCommandRunnerTest {

    private final List<String> sent = new ArrayList<>();

    private FailsafeCommandRunner runnerFor(String... commands) {
        List<String> list = List.of(commands);
        return new FailsafeCommandRunner(() -> list, sent::add);
    }

    @Test
    void alert_only_does_not_arm() {
        // AlertOnly is the calibration reaction: report and keep mining. A /hub fired
        // while the operator is tuning thresholds against a live server would break the
        // one contract that mode has.
        FailsafeCommandRunner r = runnerFor("/hub");

        r.onCommit(FailsafeReaction.AlertOnly, 0L);

        assertEquals(Status.IDLE, r.tick(0L));
        assertEquals(Status.IDLE, r.tick(5_000L));
        assertTrue(sent.isEmpty());
    }

    @Test
    void a_pause_types_the_list_one_line_a_second() {
        FailsafeCommandRunner r = runnerFor("/warp mine", "afk 5 min");
        r.onCommit(FailsafeReaction.Pause, 0L);

        assertEquals(Status.RUNNING, r.tick(0L));
        assertTrue(sent.isEmpty());                     // nothing in the commit tick itself
        assertEquals(Status.RUNNING, r.tick(1_000L));
        assertEquals(List.of("/warp mine"), sent);
        assertEquals(Status.IDLE, r.tick(2_000L));      // a Pause finishes back in IDLE
        assertEquals(List.of("/warp mine", "afk 5 min"), sent);
    }

    @Test
    void only_one_line_leaves_per_tick_after_a_stall() {
        // A lag spike that swallows three seconds must not dump the list in one tick.
        FailsafeCommandRunner r = runnerFor("a", "b", "c");
        r.onCommit(FailsafeReaction.Pause, 0L);

        r.tick(9_000L);
        assertEquals(List.of("a"), sent);
        r.tick(9_000L);
        assertEquals(List.of("a", "b"), sent);
    }

    @Test
    void a_disable_finishes_in_FINISHED() {
        FailsafeCommandRunner r = runnerFor("/hub");
        r.onCommit(FailsafeReaction.Disable, 0L);

        assertEquals(Status.RUNNING, r.tick(500L));
        assertEquals(Status.FINISHED, r.tick(1_000L));
        assertEquals(List.of("/hub"), sent);
    }

    @Test
    void an_empty_list_reproduces_todays_behaviour() {
        // The whole point of the empty default: a Disable still switches the module off
        // in the very tick of the commit, exactly as it did before this feature existed.
        FailsafeCommandRunner disable = runnerFor();
        disable.onCommit(FailsafeReaction.Disable, 0L);
        assertEquals(Status.FINISHED, disable.tick(0L));

        FailsafeCommandRunner pause = runnerFor();
        pause.onCommit(FailsafeReaction.Pause, 0L);
        assertEquals(Status.IDLE, pause.tick(0L));
    }

    @Test
    void a_commit_while_a_list_is_draining_does_not_restart_it() {
        FailsafeCommandRunner r = runnerFor("a", "b");
        r.onCommit(FailsafeReaction.Pause, 0L);
        r.tick(1_000L);                                  // "a" is out

        r.onCommit(FailsafeReaction.Pause, 1_000L);      // second trip, mid-list

        assertEquals(Status.RUNNING, r.tick(1_500L));
        assertEquals(Status.IDLE, r.tick(2_000L));       // "b" was due at the ORIGINAL cadence
        assertEquals(List.of("a", "b"), sent);
    }

    @Test
    void a_disable_landing_on_a_draining_pause_still_switches_off() {
        // EscalationPolicy promotes a Pause to a Disable on a repeat commit, which lands
        // exactly here. Refusing to restart the list must not swallow the shutdown.
        FailsafeCommandRunner r = runnerFor("a", "b");
        r.onCommit(FailsafeReaction.Pause, 0L);
        r.tick(1_000L);

        r.onCommit(FailsafeReaction.Disable, 1_000L);

        assertEquals(Status.FINISHED, r.tick(2_000L));
        assertEquals(List.of("a", "b"), sent);
    }

    @Test
    void a_pause_never_demotes_an_armed_disable() {
        FailsafeCommandRunner r = runnerFor("a", "b");
        r.onCommit(FailsafeReaction.Disable, 0L);
        r.tick(1_000L);

        r.onCommit(FailsafeReaction.Pause, 1_000L);

        assertEquals(Status.FINISHED, r.tick(2_000L));
    }

    @Test
    void deactivate_disarms_and_the_next_commit_starts_fresh() {
        FailsafeCommandRunner r = runnerFor("a", "b");
        r.onCommit(FailsafeReaction.Pause, 0L);
        r.tick(1_000L);

        r.onDeactivate();
        assertEquals(Status.IDLE, r.tick(2_000L));
        assertEquals(List.of("a"), sent);                // "b" was dropped with the sequence

        r.onCommit(FailsafeReaction.Pause, 10_000L);
        assertEquals(Status.RUNNING, r.tick(10_000L));
        r.tick(11_000L);
        assertEquals(List.of("a", "a"), sent);           // a fresh sequence, from the top
    }

    @Test
    void the_diag_token_reports_progress_and_is_empty_when_idle() {
        FailsafeCommandRunner r = runnerFor("a", "b");
        assertEquals("", r.diagToken());

        r.onCommit(FailsafeReaction.Pause, 0L);
        assertEquals("cmd:0/2", r.diagToken());
        r.tick(1_000L);
        assertEquals("cmd:1/2", r.diagToken());
        r.tick(2_000L);
        assertEquals("", r.diagToken());
    }

    @Test
    void the_list_is_read_at_commit_time() {
        // The operator may edit the setting between trips; each sequence gets the list as
        // it stood when that trip committed, not as it stood when the runner was built.
        List<String> live = new ArrayList<>(List.of("a"));
        FailsafeCommandRunner r = new FailsafeCommandRunner(() -> List.copyOf(live), sent::add);

        r.onCommit(FailsafeReaction.Pause, 0L);
        r.tick(1_000L);
        live.set(0, "b");
        r.onCommit(FailsafeReaction.Pause, 2_000L);
        r.tick(3_000L);

        assertEquals(List.of("a", "b"), sent);
    }
}
