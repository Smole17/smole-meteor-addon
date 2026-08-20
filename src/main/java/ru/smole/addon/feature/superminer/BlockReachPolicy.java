package ru.smole.addon.feature.superminer;

/**
 * How far a block actually is from the eye — to its NEAREST point, the way vanilla measures.
 *
 * <h2>The defect</h2>
 *
 * <p>Every reach gate in the module compared {@code eye.distanceToSqr(Vec3.atCenterOf(pos))}
 * against {@code range}. A block is a cube, not a point: vanilla's interaction test measures to
 * the block's box (the crosshair raycast stops on its FACE, and the server-side check is a
 * box distance), so measuring to the centre makes the module reach up to half a block less
 * straight on and up to 0.866 less corner-on than the setting says — and less than the same
 * player reaches by hand.
 *
 * <p>Reported from the seat with coordinates, which is what made it provable: feet at
 * (-1387, 97, 497), block at (-1387, 103, 497), straight overhead. Standing eye height is 1.62,
 * so the eye is at y 98.62 and the block's underside at 103.0 — <b>4.38 blocks, inside the 4.5
 * the setting allows</b>. To the centre at 103.5 it is 4.88, and that is the number the module
 * used. The client breaks that block by hand; the module refused it.
 *
 * <p>The change can only ever ADMIT blocks: the nearest point of a box is never further away
 * than its centre, so nothing that used to pass a reach gate can start failing one. And it
 * cannot create an anticheat problem, because it makes the module reach exactly what an
 * ordinary client reaches rather than more.
 *
 * <p>Note this is not the only thing that refused that block. {@code min-pitch} defaults to -60
 * and a block 4.4 blocks straight up needs about -84, so {@code BlockScanner#findVisibleAimPoint}
 * rejects every aim point on it before reach is ever consulted. Both had to go.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class BlockReachPolicy {

    private BlockReachPolicy() {}

    /**
     * Squared distance from the eye to the nearest point of the block's unit cube.
     *
     * <p>Same arithmetic as {@code AABB.distanceToSqr}: clamp the eye onto the box on each
     * axis and measure to that. Zero when the eye is inside the block.
     */
    public static double nearestDistSq(double eyeX, double eyeY, double eyeZ,
                                       int blockX, int blockY, int blockZ) {
        double dx = axisGap(eyeX, blockX);
        double dy = axisGap(eyeY, blockY);
        double dz = axisGap(eyeZ, blockZ);
        return dx * dx + dy * dy + dz * dz;
    }

    /** Whether the block is inside {@code range}, measured the way vanilla measures. */
    public static boolean withinReach(double eyeX, double eyeY, double eyeZ,
                                      int blockX, int blockY, int blockZ, double range) {
        return nearestDistSq(eyeX, eyeY, eyeZ, blockX, blockY, blockZ) <= range * range;
    }

    /** Gap from a coordinate to the [min, min+1] span the block occupies on that axis. */
    private static double axisGap(double eye, int blockMin) {
        if (eye < blockMin) return blockMin - eye;
        double blockMax = blockMin + 1.0;
        if (eye > blockMax) return eye - blockMax;
        return 0.0;
    }
}
