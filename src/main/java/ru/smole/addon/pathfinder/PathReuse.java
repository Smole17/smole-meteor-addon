package ru.smole.addon.pathfinder;
public final class PathReuse {
    private PathReuse() {}
    public static boolean shouldRecompute(boolean targetChanged, boolean brokeNearPath,
                                          boolean stuck, boolean noActivePath) {
        return targetChanged || brokeNearPath || stuck || noActivePath;
    }
}
