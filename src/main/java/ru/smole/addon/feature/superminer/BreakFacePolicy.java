package ru.smole.addon.feature.superminer;

/**
 * Which face a position-driven digging packet claims to have hit.
 *
 * <p>A break driven by the crosshair gets its face for free — vanilla reads it off the
 * {@code BlockHitResult} the ray already produced. A break driven by POSITION has no ray, so
 * the face is the one field of {@code ServerboundPlayerActionPacket} it has to invent, and
 * the two places this addon already invents one get it wrong in opposite directions:
 *
 * <ul>
 *   <li>{@code ClientPlayerInteractionManagerMixin#sendExtraBreaks} hardcodes
 *       {@code Direction.UP} for every neighbour it bursts — the roof of a block the player
 *       may be standing on top of, i.e. a face no ray from the eye can reach.</li>
 *   <li>Meteor's {@code BlockUtils#getDirection} derives it from player-versus-block
 *       geometry alone and never looks at the world, so it happily names a face buried in
 *       solid rock.</li>
 * </ul>
 *
 * <p>The right answer is already computed elsewhere in this module and thrown away:
 * {@code BlockScanner#aimCandidatePoints} walks {@code Direction.values()} keeping the faces
 * whose neighbour is air <em>and</em> which are turned toward the eye, then returns only the
 * {@code Vec3}. This class is that same rule stated once, with Meteor's pure-geometry rule
 * kept as the fallback for a block that has no exposed face at all — a buried block still
 * has to go in a packet, and "no face" is not a value the packet has.
 *
 * <p>Ties resolve to the lower face index. Which of two equally square faces is "right" is
 * arbitrary; that the same geometry always yields the same face is not — a face that
 * alternates between two values on consecutive ticks is a stream no mouse produces.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes. The {@code int} it returns is
 * a {@code Direction} ordinal, which is a silent contract with a class this file never
 * imports; {@code BreakFacePolicyTest#face_indices_match_minecraft_direction_ordinals}
 * is what keeps it honest.
 */
public final class BreakFacePolicy {

    private BreakFacePolicy() {}

    /** Face indices, matching {@code net.minecraft.core.Direction} ordinals. */
    public static final int DOWN = 0, UP = 1, NORTH = 2, SOUTH = 3, WEST = 4, EAST = 5;

    /** Number of faces a block has, and the required length of an exposure array. */
    public static final int FACES = 6;

    private static final int[] STEP_X = {0, 0, 0, 0, -1, 1};
    private static final int[] STEP_Y = {-1, 1, 0, 0, 0, 0};
    private static final int[] STEP_Z = {0, 0, -1, 1, 0, 0};

    /** The outward normal's X component for a face index. */
    public static int stepX(int face) {
        return STEP_X[face];
    }

    /** The outward normal's Y component for a face index. */
    public static int stepY(int face) {
        return STEP_Y[face];
    }

    /** The outward normal's Z component for a face index. */
    public static int stepZ(int face) {
        return STEP_Z[face];
    }

    /**
     * The face to put in the packet.
     *
     * @param dx       eye X minus block-centre X
     * @param dy       eye Y minus block-centre Y
     * @param dz       eye Z minus block-centre Z
     * @param exposed  whether the neighbour on each face is air, indexed by face; a null or
     *                 short array is read as "every face is buried"
     */
    public static int face(double dx, double dy, double dz, boolean[] exposed) {
        if (exposed != null && exposed.length >= FACES) {
            int best = -1;
            double bestDot = 0.0;   // a face the eye is not in FRONT of is not a candidate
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

        // Buried: no face is honest, so name the one the eye is nearest to. This is
        // Meteor's getDirection rule, expressed as the same dot product.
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
