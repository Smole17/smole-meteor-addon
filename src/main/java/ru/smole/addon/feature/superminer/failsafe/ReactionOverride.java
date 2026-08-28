package ru.smole.addon.feature.superminer.failsafe;

public enum ReactionOverride {

    Default,

    Pause,

    Disable,

    AlertOnly;

    public FailsafeReaction resolve(FailsafeReaction fallback) {
        return switch (this) {
            case Default -> fallback;
            case Pause -> FailsafeReaction.Pause;
            case Disable -> FailsafeReaction.Disable;
            case AlertOnly -> FailsafeReaction.AlertOnly;
        };
    }
}
