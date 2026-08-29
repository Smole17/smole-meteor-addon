package ru.smole.addon.feature.superminer;

public class WedgeEscapeLatch {

    public static final double RELOCATED_SQ = 1.0;

    private int ticksLeft;
    private double anchorX;
    private double anchorZ;
    private boolean lastEscapeFailed;

    public void arm(int ticks, double x, double z) {
        if (ticks <= 0) return;
        ticksLeft = ticks;
        anchorX = x;
        anchorZ = z;
        lastEscapeFailed = false;
    }

    public void tick(double x, double z) {
        if (ticksLeft <= 0) return;
        double dx = x - anchorX;
        double dz = z - anchorZ;
        if (dx * dx + dz * dz >= RELOCATED_SQ) {
            ticksLeft = 0;
            return;
        }
        if (--ticksLeft == 0) lastEscapeFailed = true;
    }

    public boolean failed() {
        return lastEscapeFailed;
    }

    public boolean active() {
        return ticksLeft > 0;
    }

    public boolean mayResumeMining() {
        return ticksLeft <= 0;
    }

    public void clear() {
        ticksLeft = 0;
        lastEscapeFailed = false;
    }
}
