package ru.smole.addon.feature.superminer.failsafe;

/**
 * Whether a chat suspicion is far enough from the last one that COUNTED to be a
 * separate occurrence, rather than another symptom of the same burst.
 *
 * <p>{@link FailsafeArbiter#suspect} already collapses a burst of symptoms from one
 * cause into a single commit — later suspicions of a type already queued are a
 * no-op. The chat noise valve used to count every mention as its own occurrence
 * toward its trip threshold, which meant three lines typed at an obviously-botting
 * client within a few seconds — the canonical staff burst — closed the valve on the
 * third line, at precisely the moment the arbiter already had one commit queued for
 * it. The only reachable effect of that rule was cancelling the genuine reaction it
 * existed to permit.
 *
 * <p>The fix is to count occurrences the same way the arbiter counts suspicions: a
 * burst is one. Anything inside a single reaction window (the base react delay plus
 * its jitter ceiling) is part of the same event; a repeat past that window is a new
 * one. A once-a-minute plugin broadcast is far outside any one reaction window, so it
 * still counts once per broadcast and the valve still closes on the noise it exists
 * to catch.
 *
 * <p>Pure.
 */
public final class ChatNoisePolicy {

    /** Sentinel meaning "no suspicion has ever counted yet" — always distinct. */
    public static final long NEVER = Long.MIN_VALUE;

    private ChatNoisePolicy() { }

    /**
     * @param lastCountedMs when the last suspicion that counted happened, or
     *                      {@link #NEVER} if none ever has
     * @param nowMs         when this suspicion happened
     * @param minSpacingMs  how far apart two suspicions must be to count as separate
     *                      occurrences rather than the same burst
     * @return true when this suspicion is far enough from the previous one to count
     *         as a separate occurrence rather than part of the same burst
     */
    public static boolean countsAsDistinct(long lastCountedMs, long nowMs, long minSpacingMs) {
        if (lastCountedMs == NEVER) return true;
        return nowMs - lastCountedMs >= minSpacingMs;
    }
}
