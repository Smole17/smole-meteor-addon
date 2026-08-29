package ru.smole.addon.feature.superminer.failsafe;

public enum FailsafeType {

    WORLD_CHANGE(2, "world change"),

    SERVER_SCREEN(3, "server screen"),

    MINING_FATIGUE(4, "mining fatigue"),

    FORCED_ROTATION(5, "forced rotation"),

    TELEPORT(6, "teleport"),

    PLAYER_NEARBY(7, "player nearby"),

    CHAT_MENTION(8, "chat mention");

    private final int priority;
    private final String label;

    FailsafeType(int priority, String label) {
        this.priority = priority;
        this.label = label;
    }

    public int priority() {
        return priority;
    }

    public String label() {
        return label;
    }
}
