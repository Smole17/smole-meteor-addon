package ru.smole.addon.feature;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Timing side of {@link AutoChatCommand}: holds each matched command for its rule's delay
 * and keeps the rule quiet for its cooldown afterwards. Tick-driven and free of Minecraft
 * so it can be tested.
 *
 * <p>A rule holds at most one command at a time — while one is in flight or its cooldown is
 * still running, further matches are dropped rather than queued, so a line spammed in chat
 * cannot turn into a burst of commands.
 */
public final class ChatCommandScheduler {

    private static final class State {
        private String command;
        private int delayLeft;
        private int cooldownLeft;

        private boolean inFlight() {
            return command != null;
        }
    }

    // Insertion-ordered: commands that come due on the same tick go out in the order they matched.
    private final Map<ChatCommandRow, State> states = new LinkedHashMap<>();

    /**
     * Takes a match for a rule. Returns false when the rule is busy — its previous command has
     * not gone out yet, or its cooldown has not run out — and the match is dropped.
     */
    public boolean offer(ChatCommandRow row, String command) {
        State state = states.computeIfAbsent(row, r -> new State());

        if (state.inFlight() || state.cooldownLeft > 0) return false;

        state.command = command;
        state.delayLeft = Math.max(0, row.delay());
        return true;
    }

    /** Advances one tick and returns the commands due now, in the order they were offered. */
    public List<String> tick() {
        List<String> due = new ArrayList<>();

        for (Map.Entry<ChatCommandRow, State> entry : states.entrySet()) {
            State state = entry.getValue();

            if (state.cooldownLeft > 0) state.cooldownLeft--;
            if (!state.inFlight()) continue;
            if (--state.delayLeft > 0) continue;

            due.add(state.command);
            state.command = null;
            state.cooldownLeft = Math.max(0, entry.getKey().cooldown());
        }

        return due;
    }

    /** Forgets every queued command and every running cooldown. */
    public void clear() {
        states.clear();
    }

    /**
     * Drops state for rules that are no longer configured, so a cooldown cannot outlive the
     * row it belonged to when the list is edited.
     */
    public void retain(Collection<ChatCommandRow> rows) {
        Set<ChatCommandRow> keep = new HashSet<>(rows);

        for (Iterator<ChatCommandRow> it = states.keySet().iterator(); it.hasNext(); ) {
            if (!keep.contains(it.next())) it.remove();
        }
    }
}
