package ru.smole.addon.feature.superminer;

public final class TurnVetoFuse {

    public static final double MOVED_SQ = 1.0;

    public static final int PROOF_TICKS = 6;

    private boolean armed;
    private double anchorX;
    private double anchorZ;
    private int stationaryTicks;
    private boolean suspended;

    public void refused(double x, double z, boolean walkOnOffer) {
        armed = true;
        anchorX = x;
        anchorZ = z;
        stationaryTicks = 0;
        if (!walkOnOffer) suspended = true;
    }

    public boolean tick(double x, double z, boolean escaping) {
        if (!armed) return false;

        double dx = x - anchorX;
        double dz = z - anchorZ;
        if (dx * dx + dz * dz >= MOVED_SQ) {
            clear();
            return false;
        }

        if (!escaping || suspended) return false;
        if (++stationaryTicks < PROOF_TICKS) return false;
        suspended = true;
        return true;
    }

    public boolean vetoSuspended() {
        return suspended;
    }

    public void clear() {
        armed = false;
        suspended = false;
        stationaryTicks = 0;
    }
}
