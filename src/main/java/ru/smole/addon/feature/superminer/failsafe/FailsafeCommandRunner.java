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
 * <p>Two rules carry the design:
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

    public FailsafeCommandRunner(Supplier<List<String>> commands, Consumer<String> sink) {
        this.commands = commands;
        this.sink = sink;
    }

    /** @param effective the reaction actually applied, i.e. after any escalation */
    public void onCommit(FailsafeReaction effective, long nowMs) {
        if (effective == FailsafeReaction.AlertOnly) return;

        // One-way, and BEFORE the in-flight check: an escalation that lands mid-list is
        // the case this exists for.
        if (effective == FailsafeReaction.Disable) disableWhenDone = true;

        if (sequence != null) return;

        List<String> lines = commands.get();
        sequence = new CommandSequence(lines, nowMs, CMD_GAP_MS);
        // Counted off the supplier rather than the sequence because the sequence drops
        // blanks; this is a diagnostics number, and an over-count on a list with a stray
        // empty row would read as a stall that never happened.
        total = 0;
        for (String line : lines) if (line != null && !line.isBlank()) total++;
        sent = 0;
    }

    public Status tick(long nowMs) {
        if (sequence == null) return Status.IDLE;

        String line = sequence.next(nowMs);
        if (line != null) {
            sink.accept(line);
            sent++;
        }
        if (!sequence.done()) return Status.RUNNING;

        // Finished. Clear first, so the FINISHED tick is the last one this sequence
        // reports even though the caller's toggle() will also call onDeactivate.
        boolean disable = disableWhenDone;
        clear();
        return disable ? Status.FINISHED : Status.IDLE;
    }

    /** Drops an armed list: a kick or a manual toggle must not leave one for the next
     *  activation to finish typing. */
    public void onDeactivate() {
        clear();
    }

    /** Diag-line fragment: how far through the list we are, empty when nothing is armed. */
    public String diagToken() {
        return sequence == null ? "" : "cmd:" + sent + "/" + total;
    }

    private void clear() {
        sequence = null;
        disableWhenDone = false;
        total = 0;
        sent = 0;
    }
}
