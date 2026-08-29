package ru.smole.addon.feature.superminer;

public final class RelocationWatch {

    public static final double SERVER_MOVE_BLOCKS = 2.0;

    public static final double UNEXPLAINED_BLOCKS = 8.0;

    private static final double FALL_MAX_BLOCKS = 4.0;

    private static final double WALK_STEP_BLOCKS = 1.0;

    private volatile boolean serverMoved;

    private double lastX, lastY, lastZ;
    private boolean anchored;
    private String worldKey;

    public void onServerPosition() {
        serverMoved = true;
    }

    public boolean poll(String worldKey, double x, double y, double z) {
        boolean flagged = serverMoved;
        serverMoved = false;

        boolean worldChanged = observeWorld(worldKey);

        if (!anchored) {
            anchor(x, y, z);
            anchored = true;
            return false;
        }

        if (worldChanged) {
            anchor(x, y, z);
            return true;
        }

        double dy = y - lastY;
        double horizontal = Math.hypot(x - lastX, z - lastZ);
        double moved = distance(x, y, z, lastX, lastY, lastZ);
        anchor(x, y, z);

        if (moved >= UNEXPLAINED_BLOCKS) return true;

        boolean fall = dy <= 0 && -dy <= FALL_MAX_BLOCKS && horizontal <= WALK_STEP_BLOCKS;
        return flagged && moved >= SERVER_MOVE_BLOCKS && !fall;
    }

    public void reset() {
        serverMoved = false;
        anchored = false;
        worldKey = null;
    }

    private boolean observeWorld(String key) {
        if (key == null || key.isBlank()) return false;
        if (worldKey == null) {
            worldKey = key;
            return false;
        }
        if (worldKey.equals(key)) return false;
        worldKey = key;
        return true;
    }

    private void anchor(double x, double y, double z) {
        lastX = x;
        lastY = y;
        lastZ = z;
    }

    private static double distance(double x1, double y1, double z1,
                                   double x2, double y2, double z2) {
        double dx = x1 - x2, dy = y1 - y2, dz = z1 - z2;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
