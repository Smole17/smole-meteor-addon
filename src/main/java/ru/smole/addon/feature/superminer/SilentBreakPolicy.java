package ru.smole.addon.feature.superminer;

/**
 * Whether the silent breaker drives the game mode this tick, aborts, or stays quiet.
 *
 * <p>The shape is {@code Minecraft.continueAttack}'s: the attack key held over a block is
 * DRIVE, the key coming up mid-grind is ABORT, and everything else is nothing at all.
 */
public final class SilentBreakPolicy {

    public enum Action { IDLE, DRIVE, ABORT }

    private SilentBreakPolicy() {}

    public static Action decide(boolean shouldBreak, boolean haveTarget, boolean destroying) {
        if (shouldBreak && haveTarget) return Action.DRIVE;
        return destroying ? Action.ABORT : Action.IDLE;
    }
}
