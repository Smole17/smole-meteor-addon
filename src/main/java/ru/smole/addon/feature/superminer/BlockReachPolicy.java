package ru.smole.addon.feature.superminer;

public final class BlockReachPolicy {

    private BlockReachPolicy() {}

    public static final double AIM_FACE_INSET = 0.45;

    public static double nearestDistSq(double eyeX, double eyeY, double eyeZ,
                                       int blockX, int blockY, int blockZ) {
        double dx = axisGap(eyeX, blockX);
        double dy = axisGap(eyeY, blockY);
        double dz = axisGap(eyeZ, blockZ);
        return dx * dx + dy * dy + dz * dz;
    }

    public static boolean withinReach(double eyeX, double eyeY, double eyeZ,
                                      int blockX, int blockY, int blockZ, double range) {
        return nearestDistSq(eyeX, eyeY, eyeZ, blockX, blockY, blockZ) <= range * range;
    }

    public static double aimDistSq(double eyeX, double eyeY, double eyeZ,
                                   int blockX, int blockY, int blockZ) {
        double dx = blockX + 0.5 - eyeX;
        double dy = blockY + 0.5 - eyeY;
        double dz = blockZ + 0.5 - eyeZ;
        double widest = Math.max(Math.abs(dx), Math.max(Math.abs(dy), Math.abs(dz)));
        double centreSq = dx * dx + dy * dy + dz * dz;
        return centreSq - 2.0 * AIM_FACE_INSET * widest + AIM_FACE_INSET * AIM_FACE_INSET;
    }

    public static boolean withinAimReach(double eyeX, double eyeY, double eyeZ,
                                         int blockX, int blockY, int blockZ, double range) {
        return aimDistSq(eyeX, eyeY, eyeZ, blockX, blockY, blockZ) <= range * range;
    }

    /**
     * Whether a block can be broken at all, by EITHER path, given both measures of how far
     * away it is. This is the question the selectors have to ask, and the one they were not
     * asking. There is not one reach here, there are two.
     *
     * <p>The crosshair path holds a block by resting on it, and {@code getCrosshairBlock}
     * casts a ray exactly {@code range} long at the aim points {@code aimCandidatePoints}
     * really offers -- face centres inset {@link #AIM_FACE_INSET}, never corners. So the
     * crosshair reach is {@code aimSq}.
     *
     * <p>The named path -- {@code PositionBreaker} -- reaches a block by NAMING it in the
     * packet and casts no ray at all, so it works the shell between the box and the aim
     * sphere, up to 0.87 blocks thick. That is why commit 1656dd9 reverted the aim gate:
     * refusing the whole shell cost a measured 46%. But the named break takes a block only
     * when the held tool ONE-SHOTS it, and that is the term the box gate never carried. With
     * it missing, a shell block the tool has to grind is admitted with both paths shut.
     *
     * <p>Measured 2026-08-22 over 22591 windows: 1035 aimed into that shell, the named break
     * landed zero blocks in every one, dead-aim ticks ran 7.72 against 3.72 and BPS 1.56
     * against 3.76 -- the module held the attack key against a crosshair resting on nothing
     * until the 60-tick stall watchdog freed it, which is the "tryaska" seen from the seat.
     *
     * @param nearestSq      squared distance from the eye to the nearest point of the box
     * @param aimSq          squared distance from the eye to the nearest point the head can
     *                       actually aim at -- {@link #aimDistSq}, or the measured distance to
     *                       {@code BlockScanner#visibleAimPoint} where the real shape is known
     * @param namedAvailable packet-break is switched on and may name a block this tick
     * @param oneShot        the held tool destroys this block in a single hit
     */
    public static boolean breakable(double nearestSq, double aimSq, double range,
                                    boolean namedAvailable, boolean oneShot) {
        double rangeSq = range * range;
        if (nearestSq > rangeSq) return false;
        if (aimSq <= rangeSq) return true;
        return namedAvailable && oneShot;
    }

    /**
     * {@link #breakable} on the analytic measures, for callers with no world to ask -- the
     * aim point is modelled as the inset centre of the face turned toward the eye, which is
     * the nearest point {@code aimCandidatePoints} offers on a full cube.
     */
    public static boolean breakableFrom(double eyeX, double eyeY, double eyeZ,
                                        int blockX, int blockY, int blockZ,
                                        double range, boolean namedAvailable, boolean oneShot) {
        return breakable(
            nearestDistSq(eyeX, eyeY, eyeZ, blockX, blockY, blockZ),
            aimDistSq(eyeX, eyeY, eyeZ, blockX, blockY, blockZ),
            range, namedAvailable, oneShot);
    }

    private static double axisGap(double eye, int blockMin) {
        if (eye < blockMin) return blockMin - eye;
        double blockMax = blockMin + 1.0;
        if (eye > blockMax) return eye - blockMax;
        return 0.0;
    }
}
