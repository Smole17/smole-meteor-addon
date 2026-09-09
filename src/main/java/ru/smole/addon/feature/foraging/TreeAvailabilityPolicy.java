package ru.smole.addon.feature.foraging;

/**
 * Whether a tree may be worked, from the clocks its record carries. Precedence is
 * STALLED, then REGENERATING, then DONE, then AVAILABLE.
 *
 * <p>A label is an entity and unloads with distance, so "no label seen" means two
 * different things: near the scan it means the tree is ready (after a short grace for a
 * scan that missed a tick); far from it, it means nothing, and the last sighting is
 * trusted for {@code memoryMs}. Without that, a tree the module walked away from would
 * look ready the moment its label dropped out of tracking range.
 */
public final class TreeAvailabilityPolicy {

    public static final long NEVER = Long.MIN_VALUE;
    public static final long REGEN_GRACE_MS = 3_000L;

    public enum State { AVAILABLE, REGENERATING, DONE, STALLED }

    private TreeAvailabilityPolicy() {}

    public static State state(long nowMs, long lastRegenSeenMs, boolean nearLabelScan,
                              long doneAtMs, long stalledAtMs, long memoryMs, long stallExcludeMs) {
        if (stalledAtMs != NEVER && nowMs - stalledAtMs < stallExcludeMs) return State.STALLED;
        if (lastRegenSeenMs != NEVER) {
            long hold = nearLabelScan ? REGEN_GRACE_MS : memoryMs;
            if (nowMs - lastRegenSeenMs < hold) return State.REGENERATING;
        }
        if (doneAtMs != NEVER && nowMs - doneAtMs < memoryMs) return State.DONE;
        return State.AVAILABLE;
    }
}
