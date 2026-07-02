package ru.smole.addon.feature.superminer;

/**
 * Pure per-block aim-point scatter: nudges the crosshair's target off dead
 * center by a small, deterministic-per-block amount within the plane
 * perpendicular to the view ray, so consecutive blocks are not all aimed at the
 * identical canonical point. The same seed always yields the same offset, so the
 * target is stable across ticks — a per-frame-varying target would never settle
 * in the dead zone and the block would never break. The result is clamped to the
 * block AABB so the crosshair always stays on the block. No Minecraft types.
 */
public final class AimJitter {

    private AimJitter() {}

    /**
     * @param p         canonical aim point {x, y, z}
     * @param v         view direction eye->point {x, y, z} (need not be unit)
     * @param seed      per-block seed (e.g. BlockPos.asLong())
     * @param magnitude max planar offset in blocks; &lt;= 0 returns a copy of p
     * @param min       block AABB lower bound {x, y, z} (inset from the faces)
     * @param max       block AABB upper bound {x, y, z} (inset from the faces)
     * @return jittered aim point {x, y, z}
     */
    public static double[] scatter(double[] p, double[] v, long seed,
                                   double magnitude, double[] min, double[] max) {
        if (magnitude <= 0.0) {
            return new double[]{p[0], p[1], p[2]};
        }

        double vlen = length(v[0], v[1], v[2]);
        if (vlen < 1e-9) {
            return new double[]{p[0], p[1], p[2]};
        }
        double vx = v[0] / vlen, vy = v[1] / vlen, vz = v[2] / vlen;

        // Two stable offsets in [-magnitude, magnitude] from the mixed seed.
        double u = (mix(seed) * 2.0 - 1.0) * magnitude;
        double w = (mix(seed ^ 0x9E3779B97F4A7C15L) * 2.0 - 1.0) * magnitude;

        // up = world up, unless the view is near-vertical -> use world X.
        double upx = 0, upy = 1, upz = 0;
        if (Math.abs(vy) > 0.99) { upx = 1; upy = 0; upz = 0; }

        // right = normalize(v x up)
        double rx = vy * upz - vz * upy;
        double ry = vz * upx - vx * upz;
        double rz = vx * upy - vy * upx;
        double rlen = length(rx, ry, rz);
        rx /= rlen; ry /= rlen; rz /= rlen;

        // tangent = right x v (unit: right ⟂ v, both unit)
        double tx = ry * vz - rz * vy;
        double ty = rz * vx - rx * vz;
        double tz = rx * vy - ry * vx;

        double jx = p[0] + rx * u + tx * w;
        double jy = p[1] + ry * u + ty * w;
        double jz = p[2] + rz * u + tz * w;

        return new double[]{
            clamp(jx, min[0], max[0]),
            clamp(jy, min[1], max[1]),
            clamp(jz, min[2], max[2])
        };
    }

    /** Deterministic hash of seed -> double in [0, 1) (SplitMix64 finalizer). */
    private static double mix(long z) {
        z += 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        z = z ^ (z >>> 31);
        return (z >>> 11) * 0x1.0p-53; // top 53 bits -> [0, 1)
    }

    private static double length(double x, double y, double z) {
        return Math.sqrt(x * x + y * y + z * z);
    }

    private static double clamp(double x, double lo, double hi) {
        return x < lo ? lo : (x > hi ? hi : x);
    }
}
