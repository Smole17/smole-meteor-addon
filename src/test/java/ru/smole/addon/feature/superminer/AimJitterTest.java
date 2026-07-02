package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AimJitterTest {

    private static final double[] WIDE_MIN = {-1000, -1000, -1000};
    private static final double[] WIDE_MAX = {1000, 1000, 1000};

    @Test
    void magnitude_zero_returns_canonical_point() {
        double[] p = {5.5, 64.5, -3.5};
        double[] v = {1, 0, 0};
        double[] out = AimJitter.scatter(p, v, 42L, 0.0, WIDE_MIN, WIDE_MAX);
        assertArrayEquals(p, out, 1e-12);
    }

    @Test
    void same_seed_is_deterministic() {
        double[] p = {5.5, 64.5, -3.5};
        double[] v = {0.2, -0.5, 1.0};
        double[] a = AimJitter.scatter(p, v, 777L, 0.25, WIDE_MIN, WIDE_MAX);
        double[] b = AimJitter.scatter(p, v, 777L, 0.25, WIDE_MIN, WIDE_MAX);
        assertArrayEquals(a, b, 1e-12);
    }

    @Test
    void different_seeds_scatter_differently() {
        double[] p = {5.5, 64.5, -3.5};
        double[] v = {0.2, -0.5, 1.0};
        double[] a = AimJitter.scatter(p, v, 1L, 0.25, WIDE_MIN, WIDE_MAX);
        double[] b = AimJitter.scatter(p, v, 2L, 0.25, WIDE_MIN, WIDE_MAX);
        double dist = Math.sqrt(
            (a[0] - b[0]) * (a[0] - b[0])
                + (a[1] - b[1]) * (a[1] - b[1])
                + (a[2] - b[2]) * (a[2] - b[2]));
        assertTrue(dist > 1e-6, "different seeds should move the point");
    }

    @Test
    void offset_is_perpendicular_to_view() {
        double[] p = {5.5, 64.5, -3.5};
        double[] v = {0.3, -0.7, 1.0};
        double[] out = AimJitter.scatter(p, v, 123L, 0.3, WIDE_MIN, WIDE_MAX);
        double ox = out[0] - p[0], oy = out[1] - p[1], oz = out[2] - p[2];
        double dot = ox * v[0] + oy * v[1] + oz * v[2];
        assertEquals(0.0, dot, 1e-9, "planar offset must be perpendicular to the view ray");
    }

    @Test
    void result_stays_within_block_bounds() {
        double[] p = {5.95, 64.5, -3.5}; // near a face
        double[] v = {1, 0, 0};
        double[] min = {5.1, 64.1, -3.9};
        double[] max = {5.9, 64.9, -3.1};
        double[] out = AimJitter.scatter(p, v, 999L, 0.4, min, max);
        assertTrue(out[0] >= min[0] - 1e-12 && out[0] <= max[0] + 1e-12, "x in bounds");
        assertTrue(out[1] >= min[1] - 1e-12 && out[1] <= max[1] + 1e-12, "y in bounds");
        assertTrue(out[2] >= min[2] - 1e-12 && out[2] <= max[2] + 1e-12, "z in bounds");
    }

    @Test
    void degenerate_view_returns_canonical_point() {
        double[] p = {5.5, 64.5, -3.5};
        double[] v = {0, 0, 0};
        double[] out = AimJitter.scatter(p, v, 55L, 0.3, WIDE_MIN, WIDE_MAX);
        assertArrayEquals(p, out, 1e-12);
    }

    @Test
    void near_vertical_view_uses_valid_fallback_basis() {
        double[] p = {5.5, 64.5, -3.5};
        double[] v = {0, 1, 0.001}; // near-vertical -> up=(1,0,0) fallback
        double[] out = AimJitter.scatter(p, v, 321L, 0.3, WIDE_MIN, WIDE_MAX);
        assertTrue(Double.isFinite(out[0]) && Double.isFinite(out[1]) && Double.isFinite(out[2]),
            "fallback basis must not produce NaN");
        double ox = out[0] - p[0], oy = out[1] - p[1], oz = out[2] - p[2];
        double dot = ox * v[0] + oy * v[1] + oz * v[2];
        assertEquals(0.0, dot, 1e-9, "offset perpendicular to view even in the fallback branch");
        assertTrue(ox * ox + oy * oy + oz * oz > 1e-9, "fallback still produces a real offset");
    }
}
