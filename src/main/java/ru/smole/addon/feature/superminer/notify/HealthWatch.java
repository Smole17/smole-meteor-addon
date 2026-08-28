package ru.smole.addon.feature.superminer.notify;

public final class HealthWatch {

    public enum Event { NONE, LOW_HEALTH, DEATH }

    private boolean lowArmed = true;
    private boolean deathArmed = true;

    public Event poll(float health, double threshold, double hysteresis) {
        if (health <= 0f) {
            if (!deathArmed) return Event.NONE;
            deathArmed = false;
            return Event.DEATH;
        }
        deathArmed = true;

        if (threshold <= 0.0) return Event.NONE;
        if (health >= threshold + hysteresis) lowArmed = true;
        if (health <= threshold && lowArmed) {
            lowArmed = false;
            return Event.LOW_HEALTH;
        }
        return Event.NONE;
    }

    public void reset() {
        lowArmed = true;
        deathArmed = true;
    }
}
