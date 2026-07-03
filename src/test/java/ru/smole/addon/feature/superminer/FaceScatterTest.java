package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FaceScatterTest {

    @Test
    void count_and_bounds_honored() {
        List<double[]> pts = FaceScatter.pointsOnFace(0, 1, 0, 20, new Random(1));
        assertEquals(20, pts.size());
        for (double[] p : pts) {
            for (double c : p) assertTrue(c >= 0.0 && c <= 1.0, "in [0,1]: " + c);
        }
    }

    @Test
    void face_axis_is_pinned() {
        for (double[] p : FaceScatter.pointsOnFace(0, 1, 0, 20, new Random(2))) {
            assertEquals(0.99, p[1], 1e-9); // +Y face
        }
        for (double[] p : FaceScatter.pointsOnFace(-1, 0, 0, 20, new Random(3))) {
            assertEquals(0.01, p[0], 1e-9); // -X face
        }
    }

    @Test
    void in_plane_axes_vary_and_are_not_all_center() {
        List<double[]> pts = FaceScatter.pointsOnFace(0, 1, 0, 40, new Random(4));
        boolean anyNonCenter = false;
        Set<Double> xs = new HashSet<>();
        for (double[] p : pts) {
            xs.add(p[0]);
            if (Math.abs(p[0] - 0.5) > 1e-9) anyNonCenter = true;
        }
        assertTrue(anyNonCenter, "x should not always be 0.5");
        assertTrue(xs.size() > 1, "x should vary");
    }

    @Test
    void deterministic_for_fixed_seed() {
        List<double[]> a = FaceScatter.pointsOnFace(1, 0, 0, 10, new Random(42));
        List<double[]> b = FaceScatter.pointsOnFace(1, 0, 0, 10, new Random(42));
        for (int i = 0; i < a.size(); i++) assertArrayEquals(a.get(i), b.get(i), 1e-12);
    }
}
