package ru.smole.addon.feature.superminer.webhook;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A fixed ring of recent chat lines, plus the judgement of whether a line was aimed
 * at us.
 *
 * <p>The ring exists because a single line is rarely enough: "stop" means nothing
 * without the three lines before it. The size is bounded so an idle session cannot
 * grow it, and the newest lines win when it wraps — old chatter is the part you can
 * afford to lose.
 *
 * <p><b>Known limitation.</b> Our own outgoing message is rejected only in the vanilla
 * {@code <Name> text} form. A server using a custom format such as
 * {@code [VIP] Name: text} will read our own messages back as mentions. Detecting that
 * generally would mean parsing every server's chat layout; the honest fix, if it ever
 * matters, is to correlate against {@code SendMessageEvent} rather than guess here.
 */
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

    /** @return up to {@code n} most recent lines, oldest first. */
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

    /**
     * @param selfName our player name; blank disables name matching entirely rather
     *                 than matching every line. A line is treated as our own outgoing
     *                 message — and so not a mention of us — only when the vanilla
     *                 speaker tag {@code <selfName>} appears at the very start of the
     *                 line (leading whitespace aside); the same tag appearing later in
     *                 the line, e.g. inside someone else's message about us, still
     *                 counts as a mention.
     * @param keywords extra triggers; blank entries are ignored for the same reason
     */
    public static boolean isAboutMe(String line, String selfName, List<String> keywords) {
        if (line == null || line.isBlank()) return false;
        String haystack = line.toLowerCase(Locale.ROOT);

        if (selfName != null && !selfName.isBlank()) {
            String self = selfName.toLowerCase(Locale.ROOT);
            // The vanilla speaker tag only counts as "ours" when it leads the line;
            // the same text later in the line is someone else talking about us.
            boolean ownMessage = haystack.stripLeading().startsWith("<" + self + ">");
            if (!ownMessage && haystack.contains(self)) return true;
        }

        if (keywords != null) {
            for (String k : keywords) {
                if (k == null || k.isBlank()) continue;
                if (haystack.contains(k.toLowerCase(Locale.ROOT))) return true;
            }
        }
        return false;
    }
}
