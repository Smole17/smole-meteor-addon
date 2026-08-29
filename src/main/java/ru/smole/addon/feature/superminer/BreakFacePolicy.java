package ru.smole.addon.feature.superminer;

public final class BreakFacePolicy {

    private BreakFacePolicy() {}

    public static final int DOWN = 0, UP = 1, NORTH = 2, SOUTH = 3, WEST = 4, EAST = 5;

    public static final int FACES = 6;

    private static final int[] STEP_X = {0, 0, 0, 0, -1, 1};
    private static final int[] STEP_Y = {-1, 1, 0, 0, 0, 0};
    private static final int[] STEP_Z = {0, 0, -1, 1, 0, 0};

    public static int stepX(int face) {
        return STEP_X[face];
    }

    public static int stepY(int face) {
        return STEP_Y[face];
    }

    public static int stepZ(int face) {
        return STEP_Z[face];
    }

    public static int face(double dx, double dy, double dz, boolean[] exposed) {
        if (exposed != null && exposed.length >= FACES) {
            int best = -1;
            double bestDot = 0.0;
            for (int i = 0; i < FACES; i++) {
                if (!exposed[i]) continue;
                double dot = dot(i, dx, dy, dz);
                if (dot > bestDot) {
                    bestDot = dot;
                    best = i;
                }
            }
            if (best >= 0) return best;
        }

        int best = DOWN;
        double bestDot = dot(DOWN, dx, dy, dz);
        for (int i = 1; i < FACES; i++) {
            double dot = dot(i, dx, dy, dz);
            if (dot > bestDot) {
                bestDot = dot;
                best = i;
            }
        }
        return best;
    }

    private static double dot(int face, double dx, double dy, double dz) {
        return STEP_X[face] * dx + STEP_Y[face] * dy + STEP_Z[face] * dz;
    }
}
