package ru.smole.addon.feature.superminer.failsafe;

/**
 * The reaction pinned to one detector, or {@link #Default} to follow the group-wide
 * {@code failsafe-reaction}.
 *
 * <p>One reaction for the whole layer was always a compromise. The detectors do not
 * carry the same weight: a world change is a warp somebody sent you on and there is
 * nothing left to mine at the other end, while a player standing nearby might be a
 * teammate — and answering both with the same 30-second pause means either the
 * severe one is under-served or the mild one ends the session. Pinning the reaction
 * per detector is the knob that resolves that, and it is also what makes a detector
 * safe to arm at all: a check whose false positives you do not yet trust can sit on
 * {@link #AlertOnly} while the ones you do keep their teeth.
 *
 * <p>This is a separate enum rather than a fourth constant on {@link FailsafeReaction}
 * on purpose. {@code Default} is a question about configuration, not an answer about
 * behaviour, and {@link SuperMinerFailsafe#commit}, {@link EscalationPolicy} and
 * {@link FailsafeCommandRunner} must never be handed a reaction they cannot act on.
 * Resolution happens once, where the settings are read, and everything downstream
 * keeps working in the three-valued vocabulary it already speaks.
 *
 * <p>Pure.
 */
public enum ReactionOverride {

    /** Follow {@code failsafe-reaction}. The default for every detector, which is
     *  what keeps this addition invisible to a config written before it existed. */
    Default,

    /** @see FailsafeReaction#Pause */
    Pause,

    /** @see FailsafeReaction#Disable */
    Disable,

    /** @see FailsafeReaction#AlertOnly */
    AlertOnly;

    /**
     * @param fallback the group-wide reaction, used only by {@link #Default}
     * @return the reaction this detector actually gets
     */
    public FailsafeReaction resolve(FailsafeReaction fallback) {
        return switch (this) {
            case Default -> fallback;
            case Pause -> FailsafeReaction.Pause;
            case Disable -> FailsafeReaction.Disable;
            case AlertOnly -> FailsafeReaction.AlertOnly;
        };
    }
}
