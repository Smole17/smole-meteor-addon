package ru.smole.addon.feature.superminer.webhook;

/**
 * Edge-triggered health reporting.
 *
 * <p>Level-triggered would mean a message every tick while standing in lava, and a
 * regeneration effect oscillating either side of the threshold would produce a burst
 * per second. Both are the same failure — an operator who stops reading the channel.
 * So low health fires once on the way down and re-arms only after recovering a
 * hysteresis band above the threshold.
 *
 * <p>Pure; no time needed, since the trigger is the crossing itself.
 */
public final class HealthWatch {

    public enum Event { NONE, LOW_HEALTH, DEATH }

    private boolean lowArmed = true;
    private boolean deathArmed = true;

    /**
     * @param health    current health in half-hearts, as {@code PlayerEntity#getHealth}
     * @param threshold low-health trigger; {@code <= 0} disables low health entirely
     * @param hysteresis how far above {@code threshold} health must climb to re-arm
     */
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
