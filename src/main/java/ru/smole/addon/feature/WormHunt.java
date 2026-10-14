package ru.smole.addon.feature;

import java.util.List;
import java.util.Locale;

import ru.smole.addon.util.TextUtil;

/**
 * The Minecraft-free side of {@link WormAura}: which label names a worm, which hotbar slot holds
 * the blade, and whether a floating label stands on a given body.
 *
 * <p>Names are matched as a colour-stripped, case-insensitive substring. The server writes the
 * worm as {@code [Lv 1] Badlands Worm 3/3♥} with a colour code on every piece, and the level and
 * the hearts change while the name in the middle does not.
 */
public final class WormHunt {

    /**
     * Horizontal slack past the body's half-width. A label is centred over its mob, but a mob
     * moves between the tick its label was placed and the tick it is read.
     */
    static final double HORIZONTAL_SLACK = 0.5;

    /** How far under the hitbox top a riding label may sit and still be counted as on top. */
    static final double BELOW_TOP_TOLERANCE = 0.5;

    /** How far over the hitbox top a label may float. Two lines of text and a name tag fit inside. */
    static final double ABOVE_TOP_LIMIT = 2.5;

    private WormHunt() {
    }

    /** True when {@code text}, stripped of colour codes, contains {@code needle} in any case. */
    public static boolean nameMatches(String text, String needle) {
        if (text == null || text.isEmpty()) return false;
        if (needle == null) return false;

        String wanted = needle.trim();
        if (wanted.isEmpty()) return false;

        return TextUtil.uncolored(text).toLowerCase(Locale.ROOT).contains(wanted.toLowerCase(Locale.ROOT));
    }

    /** Index of the first hotbar name that {@link #nameMatches names the blade}, or -1 for none. */
    public static int bladeSlot(List<String> hotbarNames, String bladeName) {
        for (int slot = 0; slot < hotbarNames.size(); slot++) {
            if (nameMatches(hotbarNames.get(slot), bladeName)) return slot;
        }

        return -1;
    }

    /**
     * Whether a label at ({@code dx}, {@code dz}) from a body's centre and {@code dyAboveTop} over
     * its hitbox top is standing on that body rather than on a neighbour.
     *
     * @param halfWidth half the body's hitbox width; a bigger mob carries its label further out
     */
    public static boolean hologramAbove(double dx, double dz, double dyAboveTop, double halfWidth) {
        if (dyAboveTop < -BELOW_TOP_TOLERANCE || dyAboveTop > ABOVE_TOP_LIMIT) return false;

        double reach = halfWidth + HORIZONTAL_SLACK;
        return dx * dx + dz * dz <= reach * reach;
    }
}
