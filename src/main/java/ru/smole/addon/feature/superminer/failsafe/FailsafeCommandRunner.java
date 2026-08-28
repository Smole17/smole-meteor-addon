package ru.smole.addon.feature.superminer.failsafe;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

import ru.smole.addon.feature.superminer.CommandSequence;

public final class FailsafeCommandRunner {

    public enum Status {
        IDLE,
        RUNNING,
        FINISHED
    }

    private static final long CMD_GAP_MS = 1000L;

    private final Supplier<List<String>> commands;
    private final Consumer<String> sink;

    private CommandSequence sequence;
    private int total;
    private int sent;
    private boolean disableWhenDone;
    private boolean ranThisActivation;

    public FailsafeCommandRunner(Supplier<List<String>> commands, Consumer<String> sink) {
        this.commands = commands;
        this.sink = sink;
    }

    public void onCommit(FailsafeReaction effective, long nowMs, boolean holdsControl) {
        if (effective == FailsafeReaction.AlertOnly) return;

        if (effective == FailsafeReaction.Disable) disableWhenDone = true;

        if (sequence != null) return;
        if (holdsControl) return;

        List<String> lines = commands.get();
        sequence = new CommandSequence(lines, nowMs, CMD_GAP_MS);
        total = 0;
        for (String line : lines) if (line != null && !line.isBlank()) total++;
        sent = 0;
        ranThisActivation = true;
    }

    public Status tick(long nowMs) {
        if (sequence == null) {
            if (disableWhenDone) {
                disableWhenDone = false;
                return Status.FINISHED;
            }
            return Status.IDLE;
        }

        CommandSequence seq = sequence;
        String line = seq.next(nowMs);
        if (line != null) {
            sink.accept(line);
            if (sequence == null) return Status.IDLE;
            sent++;
        }
        if (!seq.done()) return Status.RUNNING;

        boolean disable = disableWhenDone;
        clearSequence();
        return disable ? Status.FINISHED : Status.IDLE;
    }

    public void onDeactivate() {
        clearSequence();
        total = 0;
        sent = 0;
        ranThisActivation = false;
    }

    public String diagToken() {
        return ranThisActivation ? "cmd:" + sent + "/" + total : "";
    }

    private void clearSequence() {
        sequence = null;
        disableWhenDone = false;
    }
}
