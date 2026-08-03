package ru.smole.addon.feature.superminer.failsafe;

/**
 * Whether a repeated commit should promote a configured {@link FailsafeReaction#Pause}
 * into a {@link FailsafeReaction#Disable}.
 *
 * <p>{@link FailsafeArbiter} already randomises WHEN the layer reacts — a fixed
 * latency between stimulus and response is itself a tell. But nothing ever varied
 * WHAT it did: a staff member who probes the same client six times got six identical
 * 30-second pauses and six identical resumptions, which is a longer and stronger
 * signal than the one the jitter exists to hide. This rule is the other half —
 * enough commits inside a window means a person is working on the client, not a
 * warp pad they happened to walk past, and the answer to that is to stop.
 *
 * <p>{@link FailsafeReaction#AlertOnly} is exempt on purpose: it exists so the
 * operator can watch the thresholds against a live server WITHOUT the module
 * reacting, and silently turning it into a shutdown would defeat the only reason to
 * select it. A configured {@link FailsafeReaction#Disable} is likewise left alone —
 * there is nothing above it to promote to.
 *
 * <p>A non-positive {@code trips} is treated as escalation being off, not as
 * "escalate on the very first commit" — the latter would turn one benign trip into
 * a full shutdown, a far more severe change of behaviour than the knob's own name
 * suggests.
 *
 * <p>Pure.
 */
public final class EscalationPolicy {

    private EscalationPolicy() { }

    /**
     * @param configured       the reaction the operator selected
     * @param commitsInWindow  commits recorded inside the escalation window,
     *                         including the one being decided right now
     * @param trips            commits inside the window that promote a Pause
     * @return the reaction to actually apply; equal to {@code configured} when
     *         nothing was promoted
     */
    public static FailsafeReaction decide(FailsafeReaction configured, int commitsInWindow, int trips) {
        if (configured != FailsafeReaction.Pause) return configured;
        if (trips <= 0) return configured;
        return commitsInWindow >= trips ? FailsafeReaction.Disable : configured;
    }
}
