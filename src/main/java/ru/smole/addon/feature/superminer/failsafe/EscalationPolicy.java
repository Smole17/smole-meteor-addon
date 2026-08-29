package ru.smole.addon.feature.superminer.failsafe;

public final class EscalationPolicy {

    private EscalationPolicy() { }

    public static FailsafeReaction decide(FailsafeReaction configured, int commitsInWindow, int trips) {
        if (configured != FailsafeReaction.Pause) return configured;
        if (trips <= 0) return configured;
        return commitsInWindow >= trips ? FailsafeReaction.Disable : configured;
    }
}
