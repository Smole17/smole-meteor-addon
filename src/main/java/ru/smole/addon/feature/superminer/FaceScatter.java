package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Pure per-face point scatter, ported from MightyMiner's BlockUtil
 * pointsOnBlockSide: points spread across one visible face of a unit block so
 * the crosshair is never guaranteed to land dead-center. The face is given by
 * its outward normal (one axis is +/-1, the others 0). The two in-plane axes get
 * a random value in {0.2,0.3,0.4,0.5,0.6,0.7}; the face axis is pinned to 0.99
 * (normal +1) or 0.01 (normal -1). Offsets are in [0,1]^3 relative to the
 * block's minimum corner. No Minecraft types.
 */
public final class FaceScatter {

    private FaceScatter() {}

    public static List<double[]> pointsOnFace(int nx, int ny, int nz, int count, Random r) {
        List<double[]> out = new ArrayList<>(Math.max(0, count));
        for (int i = 0; i < count; i++) {
            out.add(new double[]{axisValue(nx, r), axisValue(ny, r), axisValue(nz, r)});
        }
        return out;
    }

    private static double axisValue(int normal, Random r) {
        if (normal > 0) return 0.99;
        if (normal < 0) return 0.01;
        return (r.nextInt(6) + 2) / 10.0; // in-plane: one of {0.2..0.7}
    }
}
