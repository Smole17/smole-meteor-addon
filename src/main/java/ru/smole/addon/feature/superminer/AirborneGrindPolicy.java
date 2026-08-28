package ru.smole.addon.feature.superminer;

public final class AirborneGrindPolicy {

    private AirborneGrindPolicy() {}

    public static boolean dropsGrind(boolean wasAirborne, boolean onGround, boolean grindInFlight) {
        if (!onGround) return false;
        if (!wasAirborne) return false;
        return grindInFlight;
    }
}
