package ru.smole.addon.feature.superminer;

/**
 * How far a block is from the eye — and the two different questions that phrase can mean.
 *
 * <h2>The first defect: the box</h2>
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
 * <h2>The second defect: what the box measure does NOT answer</h2>
 *
 * <p>{@link #nearestDistSq} was shipped with the claim that it "can only ever ADMIT blocks…
 * because it makes the module reach exactly what an ordinary client reaches". <b>The second
 * half of that is false and it cost about ten seconds a time.</b> An ordinary client reaches
 * what its crosshair RAY reaches, and that ray is {@code range} long and lands on an aim
 * POINT — it is not a box-distance test. The nearest point of a box is a CORNER, and
 * {@code BlockScanner#aimCandidatePoints} never offers a corner: it offers face centres, set
 * {@link #AIM_FACE_INSET} in from the face. Those are up to 0.87 blocks further away than the
 * corner the gate measured to.
 *
 * <p>So a band of positions opened where a block passed the reach gate and had no aim point
 * inside the ray at all. Reported from the seat 2026-08-20: feet at (-345, 85, 917), the module
 * locked onto (-348, 85, 921) for about ten seconds and never broke it. Nearest corner 4.35,
 * inside the 4.5 range; nearest face point 4.78, past the end of the ray. The whole chain
 * follows from that one number:
 *
 * <ol>
 *   <li>the selector keeps the block — the box gate admits it;</li>
 *   <li>{@code findVisibleAimPoint} hands back a face point 4.78 out, because it clips
 *       eye→point and so never notices the point is beyond {@code range};</li>
 *   <li>{@code getCrosshairBlock()} clips a ray of exactly {@code range} and misses;</li>
 *   <li>{@code BreakDriver#hold} refuses — the crosshair is not on a wanted block — so the
 *       attack key never goes down and vanilla breaks nothing;</li>
 *   <li>the named break refuses too on anything the tool does not one-shot;</li>
 *   <li>the unbreakable-block watchdog in {@code SuperMiner} is keyed on
 *       {@code attacking && crosshairBlock != null}, so it never counts a single tick —
 *       {@code stuck 0/0} in all 1622 windows of that session — and the block is never
 *       excluded;</li>
 *   <li>{@link DeadAimPolicy} frees the head-turn, the sweep re-picks, and picks the same
 *       still-admitted block. That loop is the "тряска" seen from the seat: a head wobbling
 *       around a block it cannot hit.</li>
 * </ol>
 *
 * <p>The old centre measure did not have this hole — not by design, but because a face point
 * on the face TURNED TOWARD THE EYE is never further than the centre, so passing the centre
 * gate implied an aim point in range. The box measure broke that implication.
 *
 * <h2>Two questions, deliberately two methods</h2>
 *
 * <p>{@link #nearestDistSq} answers <em>how far is the box</em> — the server's interaction
 * test, and the honest geometric distance. {@link #aimDistSq} answers <em>how far is the
 * nearest point the head can actually steer the crosshair onto</em>, which is what every gate
 * in front of a break has to ask. They take the same coordinates on purpose, so the pair reads
 * as a choice rather than a detail — the same shape as
 * {@link LadderSlidePolicy#holdsPosition} beside {@code minesAtFullSpeed}, and for the same
 * reason: answering one with the other is exactly the mistake that was made.
 *
 * <p>{@code aimDistSq >= nearestDistSq} always, and {@code aimDistSq <= centreDistSq} always.
 * The second half is what keeps the measured win of the box correction (descent depth
 * 12.9 → 10.1, cap engaged 42% → 22%, BPS 11.59 → 12.11): the aim gate is still strictly more
 * permissive than the centre gate it replaced. And the case the seat proved by hand survives
 * it — that ceiling block's bottom-face point is 4.43 out, still inside 4.5.
 *
 * <p>Note this is not the only thing that refused that ceiling block. {@code min-pitch}
 * defaults to -60 and a block 4.4 blocks straight up needs about -84, so
 * {@code BlockScanner#findVisibleAimPoint} rejects every aim point on it before reach is ever
 * consulted. Both had to go.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class BlockReachPolicy {

    private BlockReachPolicy() {}

    /**
     * How far inside its face an aim point sits, matching
     * {@code BlockScanner#aimCandidatePoints} — which places them at
     * {@code centre + normal * AIM_FACE_INSET}, i.e. 0.05 in from the face plane so the
     * raycast unambiguously enters the block instead of grazing a shared face.
     *
     * <p>The scanner reads this constant rather than repeating the number, because the whole
     * point of {@link #aimDistSq} is that it measures to the point the head will really use.
     * A drift between the two re-opens the hole.
     */
    public static final double AIM_FACE_INSET = 0.45;

    /**
     * Squared distance from the eye to the nearest point of the block's unit cube.
     *
     * <p>Same arithmetic as {@code AABB.distanceToSqr}: clamp the eye onto the box on each
     * axis and measure to that. Zero when the eye is inside the block.
     *
     * <p>This is the SERVER's question and the honest geometry. It is <b>not</b> the gate a
     * break belongs behind — see {@link #aimDistSq}.
     */
    public static double nearestDistSq(double eyeX, double eyeY, double eyeZ,
                                       int blockX, int blockY, int blockZ) {
        double dx = axisGap(eyeX, blockX);
        double dy = axisGap(eyeY, blockY);
        double dz = axisGap(eyeZ, blockZ);
        return dx * dx + dy * dy + dz * dz;
    }

    /** Whether the block's BOX is inside {@code range}. See {@link #withinAimReach}. */
    public static boolean withinReach(double eyeX, double eyeY, double eyeZ,
                                      int blockX, int blockY, int blockZ, double range) {
        return nearestDistSq(eyeX, eyeY, eyeZ, blockX, blockY, blockZ) <= range * range;
    }

    /**
     * Squared distance from the eye to the nearest aim point on the block — the closest place
     * the crosshair can actually come to rest.
     *
     * <p>Closed form rather than six candidates. With {@code d = centre - eye} and a face
     * normal {@code n}, the aim point is {@code centre + i*n} and
     * {@code |d + i*n|^2 = |d|^2 + 2*i*(d.n) + i^2}. A face is turned toward the eye exactly
     * when {@code d.n < 0}, and for axis-aligned normals {@code d.n} is {@code -|d_axis|}, so
     * the nearest visible face is the one on the axis with the LARGEST offset:
     *
     * <pre>|d|^2 - 2*i*max(|dx|,|dy|,|dz|) + i^2</pre>
     *
     * <p>Face exposure is deliberately not consulted — it is a world question, not a geometric
     * one, and a buried face is refused by {@code aimCandidatePoints} anyway. That makes this
     * the optimistic bound among the geometrically visible faces, which is the right direction
     * for a cheap pre-gate: {@code BlockScanner#findVisibleAimPoint} applies the exact test on
     * the points it really offers.
     */
    public static double aimDistSq(double eyeX, double eyeY, double eyeZ,
                                   int blockX, int blockY, int blockZ) {
        double dx = blockX + 0.5 - eyeX;
        double dy = blockY + 0.5 - eyeY;
        double dz = blockZ + 0.5 - eyeZ;
        double widest = Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz)));
        double centreSq = dx * dx + dy * dy + dz * dz;
        return centreSq - 2.0 * AIM_FACE_INSET * widest + AIM_FACE_INSET * AIM_FACE_INSET;
    }

    /**
     * Whether the crosshair can reach the block: whether some aim point on it lies inside the
     * {@code range}-long ray. This is the gate every selector, every break aperture and every
     * "is there work left here" count belongs behind.
     */
    public static boolean withinAimReach(double eyeX, double eyeY, double eyeZ,
                                         int blockX, int blockY, int blockZ, double range) {
        return aimDistSq(eyeX, eyeY, eyeZ, blockX, blockY, blockZ) <= range * range;
    }

    /** Gap from a coordinate to the [min, min+1] span the block occupies on that axis. */
    private static double axisGap(double eye, int blockMin) {
        if (eye < blockMin) return blockMin - eye;
        double blockMax = blockMin + 1.0;
        if (eye > blockMax) return eye - blockMax;
        return 0.0;
    }
}
