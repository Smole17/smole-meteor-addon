package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.List;

/**
 * A list of configured command lines, and when each of them is due.
 *
 * <p>One line per gap, and never more than one per call: a lag spike that swallows two
 * seconds of ticks must not dump the whole list into chat in the tick that follows. The
 * first line is due one gap AFTER the sequence opens, because the tick that opens it is
 * the tick that releases the attack key, and a command entering chat in that same tick
 * is a shape no hand produces.
 *
 * <p>Shared by the session limit and the failsafe; pure, so it can be unit-tested
 * without Minecraft classes.
 */
public final class CommandSequence {

    private final List<String> commands;
    private final long startedMs;
    private final long gapMs;
    private int sent;

    public CommandSequence(List<String> commands, long startedMs, long gapMs) {
        // Blanks are dropped here rather than skipped at send time so they do not consume
        // a slot in the cadence — a stray empty row in the settings GUI should not insert
        // a silent second into the shutdown.
        List<String> cleaned = new ArrayList<>();
        if (commands != null) {
            for (String command : commands) {
                if (command != null && !command.isBlank()) cleaned.add(command.trim());
            }
        }
        this.commands = List.copyOf(cleaned);
        this.startedMs = startedMs;
        this.gapMs = Math.max(0L, gapMs);
    }

    /** The command due at {@code nowMs}, or null if nothing is. */
    public String next(long nowMs) {
        if (done()) return null;
        if (nowMs < startedMs + gapMs * (sent + 1L)) return null;
        return commands.get(sent++);
    }

    public boolean done() {
        return sent >= commands.size();
    }
}
