package ru.smole.addon.feature.superminer.runtime;

public final class MinerClock {

    private MinerClock() { }

    public static long nowMs() {
        return System.nanoTime() / 1_000_000L;
    }
}
