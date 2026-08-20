package ru.smole.addon.feature.superminer;

/**
 * Which hotbar slot the miner should be holding, and when it is allowed to change.
 *
 * <p><b>Swapping is not free, and the cost is not the packet.</b>
 * {@code MultiPlayerGameMode.sameDestroyTarget} compares the HELD STACK as well as the
 * block position, so the tick the item in hand changes, vanilla treats the break as a
 * different break and {@code destroyProgress} goes back to zero. A swap decided mid-break
 * throws away every tick already paid for it — the same failure {@link AimCommitPolicy}
 * describes, reached through the inventory instead of through the aim — and it also puts a
 * {@code ServerboundSetCarriedItemPacket} in the middle of a dig sequence, which is a
 * shape no legitimate client produces.
 *
 * <p>Hence the rule: decide BETWEEN breaks, never during one. On a mine the tool one-shots
 * that is nearly every tick, so the restriction costs nothing where the throughput is.
 *
 * <p>Ties keep the tool in hand, and the scan is first-wins otherwise. Both are about the
 * same thing: two identical pickaxes must not make the miner swap back and forth every
 * time it re-decides.
 *
 * <p>Speeds are whatever the caller measures — {@code ItemStack.getDestroySpeed} against
 * the target state — so this stays free of Minecraft classes and unit-testable.
 */
public final class ToolSwapPolicy {

    private ToolSwapPolicy() {}

    /** Keep the slot already in hand. */
    public static final int STAY = -1;

    /**
     * The slot to swap to, or {@link #STAY}.
     *
     * @param speeds           destroy speed of each hotbar slot against the target block
     * @param currentSlot      the selected slot; out-of-range is tolerated and read as
     *                         "holding nothing useful"
     * @param breakInProgress  whether vanilla is holding {@code destroyProgress} on the
     *                         target right now
     */
    public static int bestSlot(float[] speeds, int currentSlot, boolean breakInProgress) {
        if (breakInProgress) return STAY;

        float held = currentSlot >= 0 && currentSlot < speeds.length
            ? speeds[currentSlot] : Float.NEGATIVE_INFINITY;

        int best = STAY;
        float bestSpeed = held;
        for (int i = 0; i < speeds.length; i++) {
            if (speeds[i] > bestSpeed) {
                bestSpeed = speeds[i];
                best = i;
            }
        }
        return best;
    }
}
