package ru.smole.addon.feature.superminer.notify;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class ChatWatch {

    private final String[] ring;
    private int next;
    private int size;

    public ChatWatch(int capacity) {
        this.ring = new String[Math.max(1, capacity)];
    }

    public void record(String line) {
        if (line == null || line.isBlank()) return;
        ring[next] = line;
        next = (next + 1) % ring.length;
        if (size < ring.length) size++;
    }

    public List<String> lastLines(int n) {
        int want = Math.min(Math.max(0, n), size);
        List<String> out = new ArrayList<>(want);
        for (int i = size - want; i < size; i++) {
            out.add(ring[(next - size + i + ring.length * 2) % ring.length]);
        }
        return out;
    }

    public void clear() {
        java.util.Arrays.fill(ring, null);
        next = 0;
        size = 0;
    }

    public static boolean isAboutMe(String line, String selfName, ChatKeywords keywords) {
        if (line == null || line.isBlank()) return false;

        if (selfName != null && !selfName.isBlank()) {
            String haystack = line.toLowerCase(Locale.ROOT);
            String self = selfName.toLowerCase(Locale.ROOT);
            boolean ownMessage = haystack.stripLeading().startsWith("<" + self + ">");
            if (!ownMessage && haystack.contains(self)) return true;
        }

        return keywords != null && keywords.matches(line);
    }
}
