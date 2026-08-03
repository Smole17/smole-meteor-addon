package ru.smole.addon.feature.superminer.failsafe;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The rule that stops a repeated probe from getting the same answer every time. The
 * arbiter already randomises WHEN it reacts; this is the other half — WHAT it does —
 * because six identical 30-second pauses to six identical probes is a longer and
 * stronger signal than the one the jitter was added to hide.
 */
class EscalationPolicyTest {

    private static final int TRIPS = 3;

    @Test
    void below_the_threshold_the_configured_reaction_is_unchanged() {
        assertEquals(FailsafeReaction.Pause,
            EscalationPolicy.decide(FailsafeReaction.Pause, 2, TRIPS));
    }

    @Test
    void exactly_at_the_threshold_a_pause_is_promoted() {
        // The trip that REACHES the threshold is itself the one that disables — a
        // fourth identical pause never happens. A ">" here instead of ">=" would
        // fail this and require a fourth commit to escalate.
        assertEquals(FailsafeReaction.Disable,
            EscalationPolicy.decide(FailsafeReaction.Pause, 3, TRIPS));
    }

    @Test
    void above_the_threshold_it_still_promotes() {
        // Idempotent: once the count has run past the threshold nothing un-decides
        // it, and nothing double-reacts either — the caller only ever sees Disable.
        assertEquals(FailsafeReaction.Disable,
            EscalationPolicy.decide(FailsafeReaction.Pause, 9, TRIPS));
    }

    @Test
    void alert_only_is_never_promoted_no_matter_the_count() {
        // AlertOnly exists so the operator can watch the thresholds against a live
        // server WITHOUT the module reacting. A guard that also catches AlertOnly
        // (e.g. treating it the same as Pause) would fail this at count == trips.
        assertEquals(FailsafeReaction.AlertOnly,
            EscalationPolicy.decide(FailsafeReaction.AlertOnly, TRIPS, TRIPS));
        assertEquals(FailsafeReaction.AlertOnly,
            EscalationPolicy.decide(FailsafeReaction.AlertOnly, 50, TRIPS));
    }

    @Test
    void an_already_disable_reaction_passes_through_unreported() {
        // The caller derives "was this an escalation" by comparing the returned
        // reaction against the configured one. If Disable came back for a Disable
        // that went in, they are equal and no escalation is reported — correct,
        // since nothing was actually promoted.
        assertEquals(FailsafeReaction.Disable,
            EscalationPolicy.decide(FailsafeReaction.Disable, 50, TRIPS));
    }

    @Test
    void a_non_positive_trips_never_escalates() {
        // A threshold of zero or less is a misconfiguration, not "always escalate
        // on the very first commit" — the latter would turn one benign trip into a
        // full shutdown, which is a far more severe change of behaviour than the
        // knob's own name suggests. Escalation is a no-op instead.
        assertEquals(FailsafeReaction.Pause,
            EscalationPolicy.decide(FailsafeReaction.Pause, 1, 0));
        assertEquals(FailsafeReaction.Pause,
            EscalationPolicy.decide(FailsafeReaction.Pause, 5, -1));
    }
}
