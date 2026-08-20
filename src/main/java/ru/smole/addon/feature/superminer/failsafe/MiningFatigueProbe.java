package ru.smole.addon.feature.superminer.failsafe;

/**
 * Whether the server has put Mining Fatigue on us.
 *
 * <p>The effect has no benign reading in a mine whose blocks all break in one hit.
 * Nothing there applies it, no tool grants it, and the operator did not drink it —
 * so it arrived because somebody sent it, and the two things it does are exactly the
 * two things worth reacting to. It is the cheapest anti-macro probe a server has: a
 * player notices instantly and says something or leaves, while a macro keeps swinging
 * at the same cadence into blocks that no longer break, which is the difference a log
 * review is looking for. And it silently invalidates every break time the module has
 * computed — {@code calcBlockBreakingDelta} folds the debuff in, so a client that
 * finishes a break on its old schedule is claiming a speed the server can prove it
 * did not have. Any amplifier counts for that reason; Fatigue I is enough to turn a
 * one-hit block into a multi-tick one.
 *
 * <h2>Why this reports a level and not an edge</h2>
 * The reaction outlives the rising edge. A pause runs for thirty seconds while the
 * effect runs for five minutes, so the tick on which the module is ready to look
 * again is never an edge — the debuff has been on the player the whole time. An
 * edge-triggered probe would answer QUIET there and let mining resume under it,
 * which is the one outcome this detector exists to prevent.
 *
 * <h2>Why an answered episode goes quiet</h2>
 * Reporting a level means reporting it every tick, and the arbiter clears its queue
 * on every commit — so left alone this would re-suspect on the tick after the commit
 * and again after each react delay. Under a Pause that is a handful of commits inside
 * the escalation window, which promotes a thirty-second pause to a shutdown in about
 * a second; under AlertOnly, which serves no pause at all, it is the same chat line
 * and the same Discord notification repeated for the effect's whole duration. So the
 * caller says when it has reacted, and this stays quiet until that reaction is over:
 * at a timestamp for a pause, or {@link #UNTIL_CLEARED} for a reaction that has no
 * end in time and can only be ended by the effect itself going away.
 *
 * <p>Pure; the caller does the {@code hasEffect} lookup so no Minecraft type appears
 * here.
 */
public final class MiningFatigueProbe {

    /** Pass to {@link #handled} when the reaction serves no pause, so there is no
     *  moment in time at which the effect becomes news again. Only the effect going
     *  away ends such an episode. */
    public static final long UNTIL_CLEARED = Long.MAX_VALUE;

    public enum Verdict {
        /** Nothing to say: no effect, or an episode already answered. */
        QUIET,
        /** The effect is on the player and has not been answered. Raise a
         *  suspicion. */
        PRESENT,
        /** It was there and now it is gone. Withdraw: an effect that expired inside
         *  the confirmation window explained itself, and reacting after the fact is
         *  the same self-incriminating move as chasing a reverted rotation. */
        CLEARED
    }

    private boolean present;
    private boolean handled;
    private long rearmAtMs;

    /**
     * @param fatigued whether Mining Fatigue is on the player this tick
     * @param nowMs    client-thread clock, compared against the re-arm time
     */
    public Verdict observe(boolean fatigued, long nowMs) {
        boolean was = present;
        present = fatigued;

        if (!fatigued) {
            // However the episode was answered, it is over.
            handled = false;
            return was ? Verdict.CLEARED : Verdict.QUIET;
        }

        if (handled) {
            if (nowMs < rearmAtMs) return Verdict.QUIET;
            handled = false;
        }
        return Verdict.PRESENT;
    }

    /**
     * Record that the caller has reacted to the current episode.
     *
     * @param rearmAtMs when that reaction is over and the effect becomes news again
     *                  — the end of a pause — or {@link #UNTIL_CLEARED} for a
     *                  reaction that never ends on its own
     */
    public void handled(long rearmAtMs) {
        this.handled = true;
        this.rearmAtMs = rearmAtMs;
    }

    /** Forget the effect and any episode in flight. Runs on deactivate and on a
     *  disconnect: a leftover "present" would make the first tick of the next
     *  session read as a falling edge and withdraw a suspicion belonging to it, and
     *  a leftover latch would swallow that session's first real episode. */
    public void reset() {
        present = false;
        handled = false;
    }
}
