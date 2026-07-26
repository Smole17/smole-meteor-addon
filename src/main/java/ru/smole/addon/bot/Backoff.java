package ru.smole.addon.bot;

/**
 * Exponential reconnect delay with a ceiling.
 *
 * <p>The shift is clamped before it is applied. Without the clamp a long outage walks
 * the attempt counter past 63, the shift wraps, and the delay comes out small or
 * negative — turning the one mechanism meant to stop a reconnect storm into its cause.
 */
public final class Backoff {

    private static final int MAX_SHIFT = 20;

    private final long baseMs;
    private final long maxMs;

    private int attempts;

    public Backoff(long baseMs, long maxMs) {
        this.baseMs = Math.max(1L, baseMs);
        this.maxMs = Math.max(this.baseMs, maxMs);
    }

    public long nextDelayMs() {
        long delay = baseMs << Math.min(attempts, MAX_SHIFT);
        if (attempts < MAX_SHIFT) attempts++;
        return Math.min(delay, maxMs);
    }

    /** Call on a successful READY, so the next outage starts from the base again. */
    public void reset() {
        attempts = 0;
    }
}
