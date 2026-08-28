package ru.smole.addon.feature.superminer;

public final class LadderRoutePolicy {

    private LadderRoutePolicy() {}

    public static final int MIN_RISE = 2;

    public static boolean viable(boolean climbable, int rise, boolean topStandable) {
        if (!climbable) return false;
        if (rise < MIN_RISE) return false;
        return topStandable;
    }

    public static int best(boolean[] viable) {
        for (int i = 0; i < viable.length; i++) {
            if (viable[i]) return i;
        }
        return -1;
    }

    public static boolean onRungs(int stepX, int stepY, int stepZ, int topY,
                                  int x, int y, int z) {
        if (x != stepX || z != stepZ) return false;
        return y >= stepY && y <= topY;
    }
}
