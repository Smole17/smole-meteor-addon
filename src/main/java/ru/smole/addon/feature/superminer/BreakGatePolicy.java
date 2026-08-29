package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

public final class BreakGatePolicy {

    private BreakGatePolicy() {}

    public static BreakBlocker classify(boolean breakPaused,
                                        boolean whitelistRelease,
                                        boolean floorRelease,
                                        boolean stepRelease,
                                        boolean attackLatched,
                                        boolean cursorLocked,
                                        boolean usingItem,
                                        boolean piercingWeapon,
                                        boolean blockTarget) {
        return classify(breakPaused, whitelistRelease, floorRelease, stepRelease, attackLatched,
            cursorLocked, usingItem, piercingWeapon, blockTarget, false);
    }

    public static BreakBlocker classify(boolean breakPaused,
                                        boolean whitelistRelease,
                                        boolean floorRelease,
                                        boolean stepRelease,
                                        boolean attackLatched,
                                        boolean cursorLocked,
                                        boolean usingItem,
                                        boolean piercingWeapon,
                                        boolean blockTarget,
                                        boolean cooling) {
        return classify(breakPaused, whitelistRelease, floorRelease, stepRelease, attackLatched,
            cursorLocked, usingItem, piercingWeapon, blockTarget, cooling, false);
    }

    public static BreakBlocker classify(boolean breakPaused,
                                        boolean whitelistRelease,
                                        boolean floorRelease,
                                        boolean stepRelease,
                                        boolean attackLatched,
                                        boolean cursorLocked,
                                        boolean usingItem,
                                        boolean piercingWeapon,
                                        boolean blockTarget,
                                        boolean cooling,
                                        boolean silent) {
        if (breakPaused) return BreakBlocker.PAUSED;
        if (whitelistRelease) return BreakBlocker.WHITELIST;
        if (floorRelease) return BreakBlocker.FLOOR;
        if (stepRelease) return BreakBlocker.STEP;
        if (attackLatched) return BreakBlocker.LATCH;

        if (!cursorLocked && !silent) return BreakBlocker.CURSOR;
        if (usingItem) return BreakBlocker.USING_ITEM;
        if (piercingWeapon) return BreakBlocker.PIERCING;
        if (!blockTarget) return BreakBlocker.NO_BLOCK_TARGET;

        if (cooling) return BreakBlocker.DELAY;

        return BreakBlocker.NONE;
    }

    public static String census(int[] counts) {
        BreakBlocker[] all = BreakBlocker.values();
        if (counts == null || counts.length < all.length) return "-";

        Integer[] order = new Integer[all.length];
        for (int i = 0; i < all.length; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, b) -> {
            int byCount = Integer.compare(counts[b], counts[a]);
            return byCount != 0 ? byCount : Integer.compare(a, b);
        });

        StringBuilder sb = new StringBuilder();
        for (int i : order) {
            if (!all[i].blocked() || counts[i] <= 0) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(all[i].label()).append(' ').append(counts[i]);
        }
        return sb.length() == 0 ? "-" : sb.toString();
    }

    public static String offenderTag(String blockId, int dx, int dy, int dz) {
        if (blockId == null) return "";
        return String.format(" <%s @ %+d,%+d,%+d>", blockId, dx, dy, dz);
    }

    private static final int TALLY_LIMIT = 3;

    public static String typeTally(Map<String, Integer> types) {
        if (types == null || types.isEmpty()) return "";
        List<Map.Entry<String, Integer>> order = new ArrayList<>(types.entrySet());
        order.sort(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
            .thenComparing(Map.Entry::getKey));

        StringBuilder sb = new StringBuilder(" {");
        int named = 0, tail = 0;
        for (Map.Entry<String, Integer> e : order) {
            if (named < TALLY_LIMIT) {
                if (named > 0) sb.append(' ');
                String id = e.getKey();
                int colon = id.indexOf(':');
                sb.append(colon >= 0 ? id.substring(colon + 1) : id).append(' ').append(e.getValue());
                named++;
            } else {
                tail += e.getValue();
            }
        }
        if (tail > 0) sb.append(" +").append(tail);
        return sb.append('}').toString();
    }
}
