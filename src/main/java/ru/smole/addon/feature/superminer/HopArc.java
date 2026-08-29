package ru.smole.addon.feature.superminer;

public final class HopArc {

    private int ticksLeft = 0;
    private int fromY = 0;
    private int attempts = 0;

    public enum Phase {
        IDLE,
        FLYING,
        LANDED,
        FAILED
    }

    public void reset() {
        ticksLeft = 0;
        fromY = 0;
        attempts = 0;
    }

    public void cancel() {
        ticksLeft = 0;
    }

    public Phase advance(boolean onGround, int feetY) {
        if (ticksLeft <= 0) return Phase.IDLE;
        ticksLeft--;
        if (onGround && ClimbPolicy.hopLanded(fromY, feetY)) {
            ticksLeft = 0;
            attempts = 0;
            return Phase.LANDED;
        }
        if (ticksLeft == 0) {
            attempts++;
            return Phase.FAILED;
        }
        return Phase.FLYING;
    }

    public void takeOff(int feetY) {
        ticksLeft = ClimbPolicy.HOP_TICKS;
        fromY = feetY;
    }

    public int attempts() {
        return attempts;
    }

    public boolean flying() {
        return ticksLeft > 0;
    }
}
