package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.List;

public final class CommandSequence {

    private final List<String> commands;
    private final long startedMs;
    private final long gapMs;
    private int sent;

    public CommandSequence(List<String> commands, long startedMs, long gapMs) {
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

    public String next(long nowMs) {
        if (done()) return null;
        if (nowMs < startedMs + gapMs * (sent + 1L)) return null;
        return commands.get(sent++);
    }

    public boolean done() {
        return sent >= commands.size();
    }
}
