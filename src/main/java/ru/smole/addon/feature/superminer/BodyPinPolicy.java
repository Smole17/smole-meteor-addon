package ru.smole.addon.feature.superminer;

public class BodyPinPolicy {

    private final int windowTicks;
    private final double progressEpsSq;

    private double anchorX, anchorZ;
    private boolean anchored;
    private int ticks;

    public BodyPinPolicy(int windowTicks, double progressEpsSq) {
        this.windowTicks = windowTicks;
        this.progressEpsSq = progressEpsSq;
    }

    public boolean advance(boolean pressedForward, double x, double z) {
        if (!pressedForward) {
            reset();
            return false;
        }
        if (!anchored) {
            anchorX = x;
            anchorZ = z;
            anchored = true;
            ticks = 0;
        } else {
            double dx = x - anchorX;
            double dz = z - anchorZ;
            if (dx * dx + dz * dz > progressEpsSq) {
                anchorX = x;
                anchorZ = z;
                ticks = 0;
                return false;
            }
        }
        if (++ticks < windowTicks) return false;
        ticks = 0;
        anchorX = x;
        anchorZ = z;
        return true;
    }

    public void reset() {
        anchored = false;
        ticks = 0;
    }
}
