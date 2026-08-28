package ru.smole.addon.feature.superminer;

public final class AttackLatchPolicy {

    private AttackLatchPolicy() {}

    public static boolean mustReleaseAttack(int attackCooldown, boolean screenOpen) {
        return screenOpen || attackCooldown > 0;
    }
}
