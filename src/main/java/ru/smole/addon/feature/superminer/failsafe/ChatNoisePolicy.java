package ru.smole.addon.feature.superminer.failsafe;

public final class ChatNoisePolicy {

    public static final long NEVER = Long.MIN_VALUE;

    private ChatNoisePolicy() { }

    public static boolean countsAsDistinct(long lastCountedMs, long nowMs, long minSpacingMs) {
        if (lastCountedMs == NEVER) return true;
        return nowMs - lastCountedMs >= minSpacingMs;
    }
}
