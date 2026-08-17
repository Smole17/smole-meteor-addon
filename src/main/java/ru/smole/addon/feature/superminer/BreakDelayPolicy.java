package ru.smole.addon.feature.superminer;

/**
 * Vanilla's post-break dead window, and what the sweep may do inside it.
 *
 * <p>{@code MultiPlayerGameMode.continueDestroyBlock} stamps {@code destroyDelay = 5} every
 * time a block finishes breaking in survival, and its first act on every subsequent tick is
 * {@code if (destroyDelay > 0) { --destroyDelay; return true; }}. So after each break there
 * are five ticks in which <em>no block can take damage</em>, wherever the crosshair is
 * pointing and whatever the miner does.
 *
 * <p><b>Why nothing in the module knew.</b> An instant block never goes through that method's
 * accumulating branch: {@code continueDestroyBlock} sees a new position, delegates to
 * {@code startDestroyBlock}, and that breaks the block outright without touching the field.
 * A mine the tool one-shots therefore pays the window exactly never — which is the mine the
 * ~20 BPS lawnmower was measured on, and the reason five ticks out of every cycle could stay
 * invisible in a diagnostics line built to account for a whole second.
 *
 * <p>On a mine the tool grinds it is the dominant term. Lapis under a stone pickaxe with
 * Efficiency IV is 5 ticks of progress; the cycle is 10, and half of it is this window.
 *
 * <h2>What follows from it</h2>
 *
 * <p><b>The window only runs down while the attack key is held on a block.</b>
 * {@code Minecraft.continueAttack} calls {@code continueDestroyBlock} only when the key is
 * down and {@code hitResult} is a block; with the key up it calls {@code stopDestroyBlock}
 * instead. A tick spent with the key up during the window therefore does not shorten it — the
 * five ticks are still owed afterwards — so such a tick is lost twice, and the cycle stretches
 * one-for-one.
 *
 * <p><b>Inside the window the key may be held on anything.</b> The early return happens
 * before the method looks at the position at all: no progress, no packet, no
 * {@code startDestroyBlock}. So the three releases that exist to stop vanilla breaking the
 * wrong block — the whitelist, the floor the vertical brakes are sparing, the step a carve is
 * sparing — are guarding against something that cannot happen this tick, and paying five
 * ticks a block for it. {@link #cooling} is that fact, and it is the whole of the fix: hold
 * the key through the window so it runs down under the travel to the next block, exactly as
 * it does for a player who never lets go of the mouse.
 *
 * <p>What the window does NOT excuse: {@code pause-mining-while-moving} (the operator asked
 * for the key up, and honouring it is not ours to trade), and the attack latch — with
 * {@code missTime} stamped, {@code continueAttack} returns before {@code continueDestroyBlock}
 * is reached, so holding buys no decrement and risks leaving the 10000-tick stamp in place.
 * See {@link AttackLatchPolicy}.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes; the accessor that reads the
 * field lives in {@code IMultiPlayerGameModeAccessor}.
 */
public final class BreakDelayPolicy {

    private BreakDelayPolicy() {}

    /**
     * Ticks vanilla refuses to advance any break after one finishes — the constant
     * {@code continueDestroyBlock} stamps into {@code destroyDelay}.
     *
     * <p>Not read from anywhere: it is a vanilla constant, and the code that needs it needs
     * it to reason about the field's value, not to set it.
     */
    public static final int POST_BREAK_TICKS = 5;

    /**
     * Whether vanilla is inside the post-break window, i.e. this tick cannot break anything.
     *
     * @param destroyDelay {@code MultiPlayerGameMode.destroyDelay}
     */
    public static boolean cooling(int destroyDelay) {
        return destroyDelay > 0;
    }

    /**
     * Whether a release that exists only to protect the block under the crosshair should be
     * withheld this tick.
     *
     * <p>Identical to {@link #cooling} by construction, and a separate name on purpose: the
     * two are different claims about the same field, and the second is the one a reader of
     * {@code driveBreakGate} needs to check. "Nothing can break" is an observation;
     * "therefore holding the key is harmless" is the licence, and it is only sound while the
     * first holds.
     */
    public static boolean gateMayHold(int destroyDelay) {
        return cooling(destroyDelay);
    }

    /**
     * Work thrown away when a break is abandoned part-done, in blocks.
     *
     * <p>{@code destroyProgress} is already a fraction of one block, so the sum over a window
     * is directly "how many blocks' worth of grinding was paid for and lost" — the unit the
     * loss should be read in, because ticks would need the block's own break time and that
     * varies across the face.
     *
     * @param destroyProgress the progress standing on the abandoned block, in [0, 1)
     */
    public static float lostWork(float destroyProgress) {
        return destroyProgress > 0f ? destroyProgress : 0f;
    }

    /**
     * Whether a break that was in flight last tick has been thrown away rather than finished.
     *
     * <p>The two are indistinguishable from {@code destroyProgress} alone — vanilla zeroes it
     * on a break and on an abort alike — so the caller has to say whether the block is still
     * standing. That is the same test {@code BreakDriver} makes to notice a break, kept here
     * so the two cannot disagree about what "it broke" means.
     *
     * @param hadProgress  progress standing on the block last tick, in [0, 1)
     * @param stillThere   the block is unchanged this tick, i.e. it did not break
     * @param stillOnIt    vanilla is still accumulating on that same block this tick
     */
    public static boolean abandoned(float hadProgress, boolean stillThere, boolean stillOnIt) {
        return hadProgress > 0f && stillThere && !stillOnIt;
    }
}
