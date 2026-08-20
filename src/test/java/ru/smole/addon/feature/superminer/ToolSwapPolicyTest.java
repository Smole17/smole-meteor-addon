package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Which hotbar slot the miner should be holding, and — the half that actually bites — when
 * it is allowed to change its mind.
 *
 * <p>Swapping is not free. {@code MultiPlayerGameMode.sameDestroyTarget} compares the HELD
 * STACK as well as the position, so the tick the item in hand changes, vanilla treats the
 * break as a different break and {@code destroyProgress} goes back to zero. A swap decided
 * mid-break therefore throws away every tick already paid for it — the same failure
 * {@link AimCommitPolicy} exists for, arrived at through the inventory instead of the aim —
 * and it also puts a {@code ServerboundSetCarriedItemPacket} in the middle of a dig
 * sequence, which is a shape no legitimate client produces.
 *
 * <p>So the rule is: decide between breaks, never during one. On a mine the tool one-shots
 * "between breaks" is nearly every tick, which is why this costs nothing where it matters.
 *
 * <p>Speeds are whatever the caller measures — {@code ItemStack.getDestroySpeed} against the
 * target state — so this class stays free of Minecraft classes and testable.
 */
class ToolSwapPolicyTest {

    /** The sentinel for "stay in the slot you are in". */
    private static final int STAY = -1;

    @Test
    void swaps_to_the_strictly_faster_slot() {
        float[] speeds = {1f, 8f, 3f};
        assertEquals(1, ToolSwapPolicy.bestSlot(speeds, 0, false));
    }

    @Test
    void a_slot_already_holding_the_best_tool_stays() {
        float[] speeds = {1f, 8f, 3f};
        assertEquals(STAY, ToolSwapPolicy.bestSlot(speeds, 1, false));
    }

    @Test
    void a_tie_keeps_the_tool_in_hand() {
        // Two identical pickaxes must not make the miner swap back and forth between them
        // every time it re-decides. Equal is not better.
        float[] speeds = {8f, 8f, 1f};
        assertEquals(STAY, ToolSwapPolicy.bestSlot(speeds, 0, false));
        assertEquals(STAY, ToolSwapPolicy.bestSlot(speeds, 1, false));
    }

    @Test
    void a_break_in_progress_freezes_the_choice() {
        // The one that matters. Vanilla zeroes destroyProgress when the held stack
        // changes, so a swap here throws away the grinding already paid for.
        float[] speeds = {1f, 8f, 3f};
        assertEquals(STAY, ToolSwapPolicy.bestSlot(speeds, 0, true));
    }

    @Test
    void a_hotbar_that_cannot_touch_the_block_stays() {
        // Nothing here breaks it faster than a fist. Swapping buys nothing and still costs
        // a packet.
        float[] speeds = {1f, 1f, 1f};
        assertEquals(STAY, ToolSwapPolicy.bestSlot(speeds, 2, false));
    }

    @Test
    void an_empty_hotbar_stays() {
        assertEquals(STAY, ToolSwapPolicy.bestSlot(new float[]{}, 0, false));
    }

    @Test
    void the_current_slot_being_out_of_range_still_yields_the_best() {
        // Defensive: the caller reads the slot off the player and the array off the
        // hotbar, and a disagreement must not throw in the middle of a mining tick.
        float[] speeds = {1f, 8f, 3f};
        assertEquals(1, ToolSwapPolicy.bestSlot(speeds, 99, false));
        assertEquals(1, ToolSwapPolicy.bestSlot(speeds, -4, false));
    }

    @Test
    void the_first_of_several_equal_bests_wins_when_none_is_in_hand() {
        // Determinism: re-deciding the same hotbar must give the same answer, or the miner
        // swaps between two identical tools forever.
        float[] speeds = {8f, 8f, 1f};
        assertEquals(0, ToolSwapPolicy.bestSlot(speeds, 2, false));
    }
}
