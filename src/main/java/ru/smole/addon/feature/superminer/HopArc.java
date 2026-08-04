package ru.smole.addon.feature.superminer;

/**
 * The bookkeeping of a committed step-up hop: how much of the arc is still in
 * flight, the floor it left from, and how many arcs at this destination have
 * already failed to gain a layer.
 *
 * <p>A hop is not a single-tick decision. {@link ClimbPolicy#mountable} needs
 * {@code onGround}, which is false from the very next tick, so a driver that
 * simply re-asks every tick falls through to its "not mountable" branch while the
 * body is still in the air — and whatever that branch does (release forward,
 * press a strafe, press jump again) it is not "finish the jump you started".
 * Something has to remember that an arc is in progress; this is that something.
 *
 * <p>Both jump drivers keep the same four facts and update them the same way.
 * What they do <em>with</em> the answer differs — the routeless walker must hold
 * forward through the arc itself, while the path executor's forward comes from the
 * steering and never lapses — so the phase is returned rather than acted on here.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes (mirrors
 * {@link ClimbPolicy}, whose constants it uses). The world probes stay with the
 * callers.
 */
public final class HopArc {

    private int ticksLeft = 0;
    private int fromY = 0;
    private int attempts = 0;

    /** What an arc says about the tick that just advanced it. */
    public enum Phase {
        /** No arc in flight; the caller is free to decide a take-off. */
        IDLE,
        /** Still committed. The caller must not re-decide. */
        FLYING,
        /** Back on the ground, a layer higher: the climb worked. */
        LANDED,
        /** The arc is spent and the feet are no higher than they started. */
        FAILED
    }

    /**
     * Forget everything. A different destination is a different climb, and
     * carrying a used-up attempt count into it would refuse the first legitimate
     * step-up of the next walk.
     */
    public void reset() {
        ticksLeft = 0;
        fromY = 0;
        attempts = 0;
    }

    /** Drop an arc left in flight without touching the failure count — the count
     *  is keyed to the destination and outlives a single interrupted arc. */
    public void cancel() {
        ticksLeft = 0;
    }

    /**
     * Spend one tick of an arc in flight.
     *
     * <p>Landing is measured in feet Y and not in horizontal progress: the point
     * of the hop is the layer, so coming back down on (or below) the take-off
     * floor is a failure to be counted however far forward the body drifted.
     *
     * @param onGround the body is standing again
     * @param feetY    its feet Y right now
     */
    public Phase advance(boolean onGround, int feetY) {
        if (ticksLeft <= 0) return Phase.IDLE;
        ticksLeft--;
        if (onGround && ClimbPolicy.hopLanded(fromY, feetY)) {
            ticksLeft = 0;
            attempts = 0;          // the climb worked; the next one starts fresh
            return Phase.LANDED;
        }
        if (ticksLeft == 0) {
            attempts++;            // arc spent and still on the old floor
            return Phase.FAILED;
        }
        return Phase.FLYING;
    }

    /** Commit to an arc from {@code feetY}. */
    public void takeOff(int feetY) {
        ticksLeft = ClimbPolicy.HOP_TICKS;
        fromY = feetY;
    }

    /** Consecutive arcs at this destination that did not gain a layer. Feeds
     *  {@link ClimbPolicy#climbHop}, which stops taking new ones at the bound. */
    public int attempts() {
        return attempts;
    }

    /** Whether an arc is still committed. */
    public boolean flying() {
        return ticksLeft > 0;
    }
}
