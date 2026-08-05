package ru.smole.addon.feature.superminer.failsafe;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import ru.smole.addon.feature.superminer.CommandSequence;

/**
 * The commands the operator wants typed when a failsafe commits, and when the module
 * may switch off afterwards.
 *
 * <p>Holds no Minecraft types: the configured list arrives as a supplier and the send as
 * a consumer, so the whole state machine below is unit-tested rather than argued about.
 *
 * <p>Three rules carry the design:
 *
 * <ul>
 *   <li>{@link FailsafeReaction#AlertOnly} never arms. That mode is documented as
 *       "report and keep mining", for tuning thresholds against a live server before
 *       trusting the reaction, and {@link EscalationPolicy} exempts it for the same
 *       reason. A command fired during calibration would break the only contract it has.
 *   <li>A commit that lands while a list is draining does not restart it — but a
 *       {@link FailsafeReaction#Disable} still promotes the pending outcome. "Do not
 *       retype the list" and "do not lose the shutdown" are separate concerns, and
 *       {@link EscalationPolicy} makes the collision routine: it promotes a Pause to a
 *       Disable on a repeat commit, which is precisely a Disable arriving on top of a
 *       Pause's unfinished list. Dropping it would leave the module mining after the
 *       event that was supposed to end the session. The promotion is one-way.
 *   <li>One list per episode, not one list per commit. A sustained trigger (a player
 *       standing next to the miner) re-commits every few seconds for as long as it
 *       holds, and the arbiter only collapses SIMULTANEOUS symptoms into one commit —
 *       it does nothing about a held one. Without this the list would be retyped every
 *       2-3 seconds under the default Pause reaction, which is exactly the spam-kick
 *       shape the failsafe layer exists to avoid. The caller tells {@link #onCommit}
 *       whether the failsafe already held control walking into this trip; a repeat
 *       commit inside that same hold does not re-arm, but still promotes to Disable.
 * </ul>
 */
public final class FailsafeCommandRunner {

    /** What the caller must do about this tick. */
    public enum Status {
        /** Nothing armed. Carry on. */
        IDLE,
        /** A list is draining. Stand down, but stay switched on. */
        RUNNING,
        /** The list is finished and the trip that armed it was a Disable. Switch off. */
        FINISHED
    }

    /** Time between two commands. A constant rather than a setting, for the reason it is
     *  one in SessionLimiter: two or three lines a second apart is ordinary typing, and
     *  nothing here wants tuning per server. */
    private static final long CMD_GAP_MS = 1000L;

    private final Supplier<List<String>> commands;
    private final Consumer<String> sink;

    private CommandSequence sequence;
    private int total;
    private int sent;
    private boolean disableWhenDone;
    /** Whether a sequence has armed at least once since the last {@link #onDeactivate}.
     *  {@code total == 0 && sent == 0} cannot answer that by itself — an empty
     *  configured list also finishes at 0/0 — so {@link #diagToken} needs this instead
     *  of inferring "never armed" from the counters. */
    private boolean ranThisActivation;

    public FailsafeCommandRunner(Supplier<List<String>> commands, Consumer<String> sink) {
        this.commands = commands;
        this.sink = sink;
    }

    /**
     * @param effective   the reaction actually applied, i.e. after any escalation
     * @param holdsControl whether the failsafe already held control walking INTO this
     *                     trip — sampled by the caller before this tick's own commit
     *                     could change it. True means this commit is a repeat inside an
     *                     episode that already ran its list once; false means it is the
     *                     one opening a fresh episode. (Read after the commit instead,
     *                     it would be true for even the first trip of an episode, since
     *                     a Pause commit sets its own hold before returning.)
     */
    public void onCommit(FailsafeReaction effective, long nowMs, boolean holdsControl) {
        if (effective == FailsafeReaction.AlertOnly) return;

        // One-way, and BEFORE both the in-flight and the episode check below: an
        // escalation that lands mid-list, or after the list already finished but the
        // episode is still open, is the case this exists for. Losing it would leave
        // the module mining past the event that was supposed to end the session.
        if (effective == FailsafeReaction.Disable) disableWhenDone = true;

        if (sequence != null) return;               // list still draining
        // One list per episode: a held trigger (ProximityProbe) re-commits every few
        // seconds while the failsafe still holds control from the trip that armed the
        // list. `holdsControl` sampled before this trip's own commit is exactly "was
        // there already an open episode" — see the class doc.
        if (holdsControl) return;

        List<String> lines = commands.get();
        sequence = new CommandSequence(lines, nowMs, CMD_GAP_MS);
        // Counted off the supplier rather than the sequence because the sequence drops
        // blanks; this is a diagnostics number, and an over-count on a list with a stray
        // empty row would read as a stall that never happened.
        total = 0;
        for (String line : lines) if (line != null && !line.isBlank()) total++;
        sent = 0;
        ranThisActivation = true;
    }

    public Status tick(long nowMs) {
        if (sequence == null) {
            if (disableWhenDone) {
                // A Disable was promoted after this episode's list had already run (the
                // repeat commit landed while holdsControl was still true, so onCommit
                // above refused to re-arm). There is nothing left to type, but the
                // outcome still has to land — without this branch the promotion is
                // silently lost the moment there is no in-flight sequence to finish
                // through.
                disableWhenDone = false;
                return Status.FINISHED;
            }
            return Status.IDLE;
        }

        // Snapshotted so the re-check below reads the reference this call started
        // with, not whatever onDeactivate() may have just replaced it with.
        CommandSequence seq = sequence;
        String line = seq.next(nowMs);
        if (line != null) {
            sink.accept(line);
            // sink.accept can re-enter onDeactivate() synchronously: a configured line
            // like ".toggle super-miner" reaches Meteor's ToggleCommand, which calls
            // Module.toggle() -> SuperMiner.onDeactivate() -> this class's own
            // onDeactivate(), clearing `sequence`, before accept() returns. The setting's
            // own description advertises .toggle as a valid line, so this is reachable,
            // not exotic. If it happened, the module already stood itself down; report
            // IDLE for this tick rather than dereferencing a sequence that is gone.
            if (sequence == null) return Status.IDLE;
            sent++;
        }
        if (!seq.done()) return Status.RUNNING;

        // Finished. Clear first, so the FINISHED tick is the last one this sequence
        // reports even though the caller's toggle() will also call onDeactivate.
        boolean disable = disableWhenDone;
        clearSequence();
        return disable ? Status.FINISHED : Status.IDLE;
    }

    /** Drops an armed list: a kick or a manual toggle must not leave one for the next
     *  activation to finish typing. Unlike the normal finish inside {@link #tick}, this
     *  also drops the sticky {@code sent}/{@code total} pair: {@link #diagToken} must
     *  not go on reporting a run from an activation that is now over. */
    public void onDeactivate() {
        clearSequence();
        total = 0;
        sent = 0;
        ranThisActivation = false;
    }

    /** Diag-line fragment: how far the last sequence got, e.g. {@code cmd:1/2}. Sticky
     *  on purpose — {@code sent}/{@code total} are NOT cleared when a sequence finishes,
     *  only when the next one arms (which resets them) or the module deactivates (which
     *  clears them). A diag line printed after the pause lifts still carries the
     *  evidence that the list ran and how far it got; without that a "the commands
     *  never went out" report has nothing to check, because the tick the list is armed
     *  on is also a tick that returns before reaching the diag line. Empty only before
     *  any sequence has ever armed in this activation. */
    public String diagToken() {
        return ranThisActivation ? "cmd:" + sent + "/" + total : "";
    }

    /** Clears the in-flight sequence and its one-way Disable promotion, but leaves the
     *  sticky {@code sent}/{@code total} counters alone — see {@link #diagToken}. */
    private void clearSequence() {
        sequence = null;
        disableWhenDone = false;
    }
}
