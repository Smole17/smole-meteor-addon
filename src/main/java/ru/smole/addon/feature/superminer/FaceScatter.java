package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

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
        return (r.nextInt(6) + 2) / 10.0;
    }
}
