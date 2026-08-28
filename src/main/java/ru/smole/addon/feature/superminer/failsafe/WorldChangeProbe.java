package ru.smole.addon.feature.superminer.failsafe;

public final class WorldChangeProbe {

    public enum Verdict {
        FIRST,
        SAME,
        CHANGED
    }

    private String key;

    public Verdict observe(String worldKey) {
        if (worldKey == null || worldKey.isBlank()) return Verdict.SAME;
        if (key == null) {
            key = worldKey;
            return Verdict.FIRST;
        }
        if (key.equals(worldKey)) return Verdict.SAME;
        key = worldKey;
        return Verdict.CHANGED;
    }

    public String current() {
        return key;
    }

    public void reset() {
        key = null;
    }
}
