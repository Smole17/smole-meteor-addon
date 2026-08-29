package ru.smole.addon.feature.superminer;

public final class GrindHoldPolicy {

    private GrindHoldPolicy() {}

    public static final float HELD_TREMOR_SCALE = 0.2f;

    public static float tremorScale(float baseScale, boolean commits, float destroyProgress) {
        return tremorScale(baseScale, commits, destroyProgress, false);
    }

    /**
     * As above, but the crosshair being ON the committed block is reason enough.
     *
     * <p><b>Progress alone is a chicken-and-egg on the block that needs this most.</b> The
     * tick the head arrives, {@code destroyProgress} is zero — nothing has been paid for
     * yet — so the full excursion is applied at exactly the moment vanilla is trying to
     * open the break. One 3.6-degree crossing of the boundary and
     * {@code continueDestroyBlock} delegates to {@code startDestroyBlock} on the
     * neighbour, so the target is back at zero and arrives at the next tick in the same
     * state. The wobble's 0.85s yaw period puts one or two crossings inside every second
     * the head is parked near an edge, which is under the two seconds a wrong-tier block
     * takes: the gate meant to protect a paid-for break can be what stops one being paid
     * for at all.
     *
     * <p>So the still starts when the crosshair GETS there, not when the progress shows.
     * It costs nothing anywhere else: {@code commits} is false on every block the glide
     * takes in passing, and travel and the whole post-break window are unaffected because
     * the crosshair is not on the committed block during either.
     *
     * @param crosshairOnTarget vanilla's crosshair block IS the committed target this tick
     */
    public static float tremorScale(float baseScale, boolean commits, float destroyProgress,
                                    boolean crosshairOnTarget) {
        if (!commits || (destroyProgress <= 0f && !crosshairOnTarget)) return baseScale;
        return Math.min(baseScale, HELD_TREMOR_SCALE);
    }
}
