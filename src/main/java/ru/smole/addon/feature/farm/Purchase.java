package ru.smole.addon.feature.farm;

/**
 * One thing that can be bought, with what it costs and what it earns.
 *
 * <p>{@code seenAt} is the age of the reading the price came from — the menu's for a tier, the
 * display's for a level — which is what decides whether the row is still worth believing.
 */
public record Purchase(String crop, Kind kind, String label, double cost, double gain,
                       boolean locked, Integer requiredLevel, long seenAt) {

    public enum Kind {
        /** A crop level, bought at the crop's own display. */
        LEVEL,
        /** A "прокачка" tier, bought from the upgrades menu. */
        TIER
    }

    public double paybackSeconds() {
        return gain <= 0 ? Double.POSITIVE_INFINITY : cost / gain;
    }
}
