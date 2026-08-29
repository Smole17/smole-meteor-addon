package ru.smole.addon.feature.superminer;

public final class DescentDepthPolicy {

    private DescentDepthPolicy() {}

    public static boolean capped(int feetY, int cycleTopY, int maxDepth, boolean bandHasMass) {
        if (maxDepth <= 0) return false;
        if (feetY > cycleTopY - maxDepth) return false;
        return bandHasMass;
    }

    public static int starvationProbeY(int feetY, int cycleTopY, int maxDepth) {
        return Math.min(cycleTopY - maxDepth, feetY);
    }

    public static boolean floorAllowed(boolean capped, boolean dwelling, boolean walkHold,
                                       boolean descendNow, boolean topDownAllows) {
        if (capped || dwelling || walkHold) return false;
        return descendNow || topDownAllows;
    }

    public static int trackTop(int feetY, int cycleTopY, int maxDepth) {
        if (feetY > cycleTopY) return feetY;
        if (maxDepth <= 0) return cycleTopY;
        if (cycleTopY - feetY > 2 * maxDepth) return feetY;
        return cycleTopY;
    }
}
