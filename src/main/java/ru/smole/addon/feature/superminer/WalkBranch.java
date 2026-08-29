package ru.smole.addon.feature.superminer;

public enum WalkBranch {

    TO_MINING("mine"),

    NO_TARGET("notgt"),

    DIRECT("dir"),

    COOLDOWN("cd"),

    PATH("path"),

    CREEP("creep"),

    GIVE_UP("giv"),

    ARRIVED("arr"),

    NO_SPOT("spot0"),

    STEP("step");

    private final String label;

    WalkBranch(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public static String census(int[] counts) {
        WalkBranch[] all = values();
        if (counts == null || counts.length < all.length) return "-";

        Integer[] order = new Integer[all.length];
        for (int i = 0; i < all.length; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, b) -> {
            int byCount = Integer.compare(counts[b], counts[a]);
            return byCount != 0 ? byCount : Integer.compare(a, b);
        });

        StringBuilder sb = new StringBuilder();
        for (int i : order) {
            if (counts[i] <= 0) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(all[i].label()).append(' ').append(counts[i]);
        }
        return sb.length() == 0 ? "-" : sb.toString();
    }
}
