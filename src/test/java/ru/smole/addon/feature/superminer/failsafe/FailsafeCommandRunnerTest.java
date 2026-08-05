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

        r.onCommit(FailsafeReaction.AlertOnly, 0L, false);

        assertEquals(Status.IDLE, r.tick(0L));
        assertEquals(Status.IDLE, r.tick(5_000L));
        assertTrue(sent.isEmpty());
    }

    @Test
    void a_pause_types_the_list_one_line_a_second() {
        FailsafeCommandRunner r = runnerFor("/warp mine", "afk 5 min");
        r.onCommit(FailsafeReaction.Pause, 0L, false);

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
        r.onCommit(FailsafeReaction.Pause, 0L, false);

        r.tick(9_000L);
        assertEquals(List.of("a"), sent);
        r.tick(9_000L);
        assertEquals(List.of("a", "b"), sent);
    }

    @Test
    void a_disable_finishes_in_FINISHED() {
        FailsafeCommandRunner r = runnerFor("/hub");
        r.onCommit(FailsafeReaction.Disable, 0L, false);

        assertEquals(Status.RUNNING, r.tick(500L));
        assertEquals(Status.FINISHED, r.tick(1_000L));
        assertEquals(List.of("/hub"), sent);
    }

    @Test
    void an_empty_list_reproduces_todays_behaviour() {
        // The whole point of the empty default: a Disable still switches the module off
        // in the very tick of the commit, exactly as it did before this feature existed.
        FailsafeCommandRunner disable = runnerFor();
        disable.onCommit(FailsafeReaction.Disable, 0L, false);
        assertEquals(Status.FINISHED, disable.tick(0L));

        FailsafeCommandRunner pause = runnerFor();
        pause.onCommit(FailsafeReaction.Pause, 0L, false);
        assertEquals(Status.IDLE, pause.tick(0L));
    }

    @Test
    void a_commit_while_a_list_is_draining_does_not_restart_it() {
        FailsafeCommandRunner r = runnerFor("a", "b");
        r.onCommit(FailsafeReaction.Pause, 0L, false);
        r.tick(1_000L);                                  // "a" is out

        // The failsafe already holds control from the first trip, but the in-flight
        // check (sequence != null) is what declines here, ahead of the episode check --
        // holdsControl=true just matches what the caller would actually observe.
        r.onCommit(FailsafeReaction.Pause, 1_000L, true); // second trip, mid-list

        assertEquals(Status.RUNNING, r.tick(1_500L));
        assertEquals(Status.IDLE, r.tick(2_000L));       // "b" was due at the ORIGINAL cadence
        assertEquals(List.of("a", "b"), sent);
    }

    @Test
    void a_disable_landing_on_a_draining_pause_still_switches_off() {
        // EscalationPolicy promotes a Pause to a Disable on a repeat commit, which lands
        // exactly here. Refusing to restart the list must not swallow the shutdown.
        FailsafeCommandRunner r = runnerFor("a", "b");
        r.onCommit(FailsafeReaction.Pause, 0L, false);
        r.tick(1_000L);

        r.onCommit(FailsafeReaction.Disable, 1_000L, true); // mid-list, control still held

        assertEquals(Status.FINISHED, r.tick(2_000L));
        assertEquals(List.of("a", "b"), sent);
    }

    @Test
    void a_pause_never_demotes_an_armed_disable() {
        FailsafeCommandRunner r = runnerFor("a", "b");
        r.onCommit(FailsafeReaction.Disable, 0L, false);
        r.tick(1_000L);

        r.onCommit(FailsafeReaction.Pause, 1_000L, true);

        assertEquals(Status.FINISHED, r.tick(2_000L));
    }

    @Test
    void deactivate_disarms_and_the_next_commit_starts_fresh() {
        FailsafeCommandRunner r = runnerFor("a", "b");
        r.onCommit(FailsafeReaction.Pause, 0L, false);
        r.tick(1_000L);

        r.onDeactivate();
        assertEquals(Status.IDLE, r.tick(2_000L));
        assertEquals(List.of("a"), sent);                // "b" was dropped with the sequence

        // onDeactivate is also what closes an episode when the module itself stops, so
        // the next commit is fresh regardless of any prior hold.
        r.onCommit(FailsafeReaction.Pause, 10_000L, false);
        assertEquals(Status.RUNNING, r.tick(10_000L));
        r.tick(11_000L);
        assertEquals(List.of("a", "a"), sent);           // a fresh sequence, from the top
    }

    @Test
    void the_diag_token_reports_progress_and_then_stays_sticky() {
        // Amended for F2: sent/total used to clear the moment a sequence finished, which
        // made cmd:<n>/<n> unreachable -- every tick a sequence is armed on returns
        // before the diag line is even printed, so the token had to survive PAST the
        // finish to ever be observed. It is now sticky until the next arm or deactivate.
        FailsafeCommandRunner r = runnerFor("a", "b");
        assertEquals("", r.diagToken());

        r.onCommit(FailsafeReaction.Pause, 0L, false);
        assertEquals("cmd:0/2", r.diagToken());
        r.tick(1_000L);
        assertEquals("cmd:1/2", r.diagToken());
        r.tick(2_000L);
        assertEquals("cmd:2/2", r.diagToken());          // sticky, not ""
    }

    @Test
    void the_list_is_read_at_commit_time() {
        // The operator may edit the setting between trips; each sequence gets the list as
        // it stood when that trip committed, not as it stood when the runner was built.
        List<String> live = new ArrayList<>(List.of("a"));
        FailsafeCommandRunner r = new FailsafeCommandRunner(() -> List.copyOf(live), sent::add);

        r.onCommit(FailsafeReaction.Pause, 0L, false);
        r.tick(1_000L);
        live.set(0, "b");
        // A second, unrelated trip once the first has fully drained -- not a repeat
        // commit inside the same episode -- so this is fresh (holdsControl=false).
        r.onCommit(FailsafeReaction.Pause, 2_000L, false);
        r.tick(3_000L);

        assertEquals(List.of("a", "b"), sent);
    }

    @Test
    void a_line_that_deactivates_the_module_mid_send_does_not_throw() {
        // F1: ".toggle super-miner" -- a line the setting's own description advertises
        // -- reaches Meteor's ToggleCommand, which calls Module.toggle() SYNCHRONOUSLY,
        // which runs SuperMiner.onDeactivate(), which calls this runner's own
        // onDeactivate() and clears `sequence` before the sink call returns. tick() must
        // not dereference the sequence it started the call with once that has happened.
        FailsafeCommandRunner[] holder = new FailsafeCommandRunner[1];
        FailsafeCommandRunner r = new FailsafeCommandRunner(
            () -> List.of(".toggle super-miner"),
            line -> holder[0].onDeactivate());
        holder[0] = r;

        r.onCommit(FailsafeReaction.Disable, 0L, false);

        assertEquals(Status.IDLE, r.tick(1_000L));   // must not throw NPE
        assertEquals("", r.diagToken());             // onDeactivate cleared everything
    }

    @Test
    void a_repeat_commit_inside_an_open_episode_does_not_retype_the_list() {
        // F3: ProximityProbe re-suspects every tick a player stands nearby, and the
        // arbiter only collapses SIMULTANEOUS symptoms into one commit -- it does
        // nothing for a held one. Under the default Pause reaction that used to retype
        // the list roughly every 2.5s for as long as the player stood there. One list
        // per episode: while the failsafe still holds control from the trip that armed
        // the list (holdsControl=true), further commits must not re-arm it.
        FailsafeCommandRunner r = runnerFor("/hub");
        r.onCommit(FailsafeReaction.Pause, 0L, false);   // opens the episode
        assertEquals(Status.RUNNING, r.tick(0L));
        assertEquals(Status.IDLE, r.tick(1_000L));       // list drains; control still held
        assertEquals(List.of("/hub"), sent);

        r.onCommit(FailsafeReaction.Pause, 2_500L, true); // repeat commit, same episode
        assertEquals(Status.IDLE, r.tick(2_500L));
        assertEquals(List.of("/hub"), sent);               // NOT retyped

        r.onCommit(FailsafeReaction.Pause, 5_000L, true);  // a third repeat
        assertEquals(Status.IDLE, r.tick(5_000L));
        assertEquals(List.of("/hub"), sent);
    }

    @Test
    void a_new_intrusion_after_the_episode_closes_arms_the_list_again() {
        // The other half of F3: once holdsControl reports false -- mining has actually
        // resumed -- a fresh intrusion is a new episode and types the list again.
        FailsafeCommandRunner r = runnerFor("/hub");
        r.onCommit(FailsafeReaction.Pause, 0L, false);
        r.tick(0L);
        r.tick(1_000L);
        assertEquals(List.of("/hub"), sent);

        r.onCommit(FailsafeReaction.Pause, 40_000L, false); // control was released; fresh
        assertEquals(Status.RUNNING, r.tick(40_000L));
        assertEquals(Status.IDLE, r.tick(41_000L));
        assertEquals(List.of("/hub", "/hub"), sent);
    }

    @Test
    void a_disable_promoted_during_an_open_episode_still_switches_off() {
        // F3's sharp edge: EscalationPolicy can promote a REPEAT commit to Disable, and
        // by the time that repeat lands the episode's own list may already have finished
        // draining -- there is no in-flight sequence left for the promotion to ride to
        // FINISHED on. Losing the shutdown here is the one failure this design has
        // always refused.
        FailsafeCommandRunner r = runnerFor("/hub");
        r.onCommit(FailsafeReaction.Pause, 0L, false);
        r.tick(0L);
        r.tick(1_000L);                       // list finished; episode still open
        assertEquals(List.of("/hub"), sent);

        r.onCommit(FailsafeReaction.Disable, 2_500L, true); // repeat commit, escalated
        assertEquals(Status.FINISHED, r.tick(2_500L));
        assertEquals(List.of("/hub"), sent);  // not retyped -- the promotion alone finishes it
    }
}
