package ru.smole.addon.feature.superminer.runtime;

/**
 * The miner's clock: monotonic milliseconds.
 *
 * <p>Its own home because the semantics are load-bearing and easy to get wrong.
 * This is {@code System.nanoTime()} scaled down — it never goes backwards, which
 * is what every rate limit, cooldown, ease duration and per-frame delta in the
 * module depends on — but its origin is <em>arbitrary and not the epoch</em>.
 * Feeding one of these values to {@code Instant.ofEpochMilli} stamps 1970. Take
 * differences; never treat one as a date.
 */
public final class MinerClock {

    private MinerClock() { }

    public static long nowMs() {
        return System.nanoTime() / 1_000_000L;
    }
}
