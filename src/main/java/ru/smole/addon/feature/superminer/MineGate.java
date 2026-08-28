package ru.smole.addon.feature.superminer;

public enum MineGate {

    ENTERED("mining", false),

    NO_REACHABLE("nr", true),

    WALK_WINS("walk", true),

    NO_CANDIDATE("nocand", true),

    WEDGE("wedge", true);

    private final String label;
    private final boolean refused;

    MineGate(String label, boolean refused) {
        this.label = label;
        this.refused = refused;
    }

    public String label() {
        return label;
    }

    public boolean refused() {
        return refused;
    }

    public static MineGate classify(boolean hasReachable, boolean mineWins,
                                    boolean wedgeBarred, boolean hasCandidate) {
        if (!hasReachable) return NO_REACHABLE;
        if (!mineWins) return WALK_WINS;
        if (wedgeBarred) return WEDGE;
        return hasCandidate ? ENTERED : NO_CANDIDATE;
    }

    public static String census(int[] counts) {
        MineGate[] all = values();
        if (counts == null || counts.length < all.length) return "-";

        Integer[] order = new Integer[all.length];
        for (int i = 0; i < all.length; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, b) -> {
            int byCount = Integer.compare(counts[b], counts[a]);
            return byCount != 0 ? byCount : Integer.compare(a, b);
        });

        StringBuilder sb = new StringBuilder();
        for (int i : order) {
            if (!all[i].refused() || counts[i] <= 0) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(all[i].label()).append(' ').append(counts[i]);
        }
        return sb.length() == 0 ? "-" : sb.toString();
    }
}
