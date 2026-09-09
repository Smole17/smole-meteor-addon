package ru.smole.addon.feature.foraging;

import java.util.List;
import java.util.Locale;

import ru.smole.addon.util.TextUtil;

/**
 * Which hotbar slot to hold for a kind of tree. A mushroom tree takes the Mushroom Axe and
 * nothing else — the axe "only harvests connected mushroom stems". Every other kind takes
 * the fastest axe that is NOT the Mushroom Axe, a tie keeping the slot already held so the
 * hotbar does not flicker between equals. No suitable slot means the kind is not eligible.
 *
 * <p>"Pickaxe" contains "axe"; the word boundary in {@link #isAxeName} is what keeps the
 * pickaxe out.
 */
public final class ForagingToolPolicy {

    public static final int NONE = -1;

    private ForagingToolPolicy() {}

    /** True when {@code text}, stripped of colour codes, contains {@code needle} in any case. */
    public static boolean nameMatches(String text, String needle) {
        if (text == null || text.isEmpty() || needle == null) return false;
        String wanted = needle.trim();
        if (wanted.isEmpty()) return false;
        return TextUtil.uncolored(text).toLowerCase(Locale.ROOT).contains(wanted.toLowerCase(Locale.ROOT));
    }

    /** {@link #nameMatches} on a whole word, so "Pickaxe" does not answer to "Axe". */
    static boolean isAxeName(String text, String needle) {
        if (text == null || text.isEmpty() || needle == null) return false;
        String wanted = needle.trim().toLowerCase(Locale.ROOT);
        if (wanted.isEmpty()) return false;
        String plain = TextUtil.uncolored(text).toLowerCase(Locale.ROOT);
        int at = plain.indexOf(wanted);
        while (at >= 0) {
            boolean startOk = at == 0 || !Character.isLetter(plain.charAt(at - 1));
            int end = at + wanted.length();
            boolean endOk = end == plain.length() || !Character.isLetter(plain.charAt(end));
            if (startOk && endOk) return true;
            at = plain.indexOf(wanted, at + 1);
        }
        return false;
    }

    public static int slotFor(TreeKind kind, List<String> hotbarNames, float[] speeds, int currentSlot,
                              String mushroomAxeName, String axeName) {
        if (kind == null) return NONE;
        int slots = Math.min(hotbarNames.size(), speeds.length);

        if (kind.mushroom()) {
            for (int i = 0; i < slots; i++) {
                if (nameMatches(hotbarNames.get(i), mushroomAxeName)) return i;
            }
            return NONE;
        }

        int best = NONE;
        float bestSpeed = -Float.MAX_VALUE;
        for (int i = 0; i < slots; i++) {
            String name = hotbarNames.get(i);
            if (!isAxeName(name, axeName) || nameMatches(name, mushroomAxeName)) continue;
            float speed = speeds[i];
            if (speed > bestSpeed || (speed == bestSpeed && i == currentSlot)) {
                best = i;
                bestSpeed = speed;
            }
        }
        return best;
    }
}
