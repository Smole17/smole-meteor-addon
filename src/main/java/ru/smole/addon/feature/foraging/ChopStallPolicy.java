package ru.smole.addon.feature.foraging;

/**
 * Two clocks against the committed tree. While chopping, no progress line for
 * {@code chopStallMs} means the server is refusing this tree — wrong tool, protected, a
 * log the client can reach and the server disagrees. While not chopping, {@code
 * approachTimeoutMs} since the commit (or since the last chop) means the pathfinder cannot
 * get there. Either verdict is the caller's cue to mark the tree stalled and move on.
 */
public final class ChopStallPolicy {

    public static final long NEVER = Long.MIN_VALUE;

    public enum Verdict { NONE, CHOP_STALL, APPROACH_TIMEOUT }

    private long committedAt = NEVER;
    private long firstChopAt = NEVER;
    private long lastChopAt = NEVER;
    private long lastProgressAt = NEVER;

    public void commit(long nowMs) {
        committedAt = nowMs;
        firstChopAt = NEVER;
        lastChopAt = NEVER;
        lastProgressAt = NEVER;
    }

    public void release() {
        committedAt = NEVER;
        firstChopAt = NEVER;
        lastChopAt = NEVER;
        lastProgressAt = NEVER;
    }

    public boolean committed() {
        return committedAt != NEVER;
    }

    /** Call once per tick spent in MINING against the committed tree. */
    public void chopping(long nowMs) {
        if (firstChopAt == NEVER) firstChopAt = nowMs;
        lastChopAt = nowMs;
    }

    public void progress(long nowMs) {
        lastProgressAt = nowMs;
    }

    public Verdict verdict(long nowMs, boolean chopping, long chopStallMs, long approachTimeoutMs) {
        if (committedAt == NEVER) return Verdict.NONE;
        if (chopping && firstChopAt != NEVER) {
            long base = Math.max(firstChopAt, lastProgressAt);
            return nowMs - base >= chopStallMs ? Verdict.CHOP_STALL : Verdict.NONE;
        }
        long base = firstChopAt == NEVER ? committedAt : Math.max(lastChopAt, lastProgressAt);
        return nowMs - base >= approachTimeoutMs ? Verdict.APPROACH_TIMEOUT : Verdict.NONE;
    }
}
