package ru.smole.addon.feature.superminer;

import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Which face a hand-written digging packet claims to have hit.
 *
 * <p>The face is not decoration. It is the one field of
 * {@code ServerboundPlayerActionPacket} a position-driven break has to invent, because
 * nothing raycast it — and the two places this addon already invents one get it wrong in
 * opposite ways. {@code ClientPlayerInteractionManagerMixin#sendExtraBreaks} hardcodes
 * {@code Direction.UP} for every neighbour it bursts, which claims the roof of a block the
 * player may be standing on top of; Meteor's {@code BlockUtils.getDirection} derives it from
 * player-versus-block geometry alone, so it can name a face buried in solid rock.
 *
 * <p>The scanner already computes the right answer and throws it away:
 * {@code BlockScanner#aimCandidatePoints} walks {@code Direction.values()} keeping only the
 * faces turned toward the eye whose neighbour is air, and returns the {@code Vec3} without
 * the {@code Direction}. This is that rule, made explicit — prefer an EXPOSED face the eye
 * is in front of, and fall back to pure geometry only when the block is buried.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes; the one test that does touch
 * {@link Direction} is the ordinal guard, and it exists because the indices below are a
 * silent contract with a class this file otherwise never mentions.
 */
class BreakFacePolicyTest {

    /** No neighbour is air — every face is buried. */
    private static boolean[] buried() {
        return new boolean[6];
    }

    private static boolean[] exposed(int... faces) {
        boolean[] e = new boolean[6];
        for (int f : faces) e[f] = true;
        return e;
    }

    @Test
    void picks_the_exposed_face_the_eye_stands_squarely_in_front_of() {
        // Eye three blocks east of the block centre, level with it; its east face is open.
        assertEquals(BreakFacePolicy.EAST,
            BreakFacePolicy.face(3.0, 0.0, 0.0, exposed(BreakFacePolicy.EAST)));
    }

    @Test
    void an_exposed_face_turned_away_from_the_eye_is_not_a_candidate() {
        // Only the WEST face is open, and the eye is to the east — that face is on the far
        // side of the block. Claiming it would be claiming a hit through the block.
        assertEquals(BreakFacePolicy.EAST,
            BreakFacePolicy.face(3.0, 0.0, 0.0, exposed(BreakFacePolicy.WEST)));
    }

    @Test
    void prefers_the_face_the_eye_is_most_squarely_in_front_of() {
        // Eye is above and slightly east; both the top and the east side are open.
        // The steeper of the two is the one a ray would actually land on.
        assertEquals(BreakFacePolicy.UP,
            BreakFacePolicy.face(0.4, 2.0, 0.0, exposed(BreakFacePolicy.UP, BreakFacePolicy.EAST)));
        assertEquals(BreakFacePolicy.EAST,
            BreakFacePolicy.face(2.0, 0.4, 0.0, exposed(BreakFacePolicy.UP, BreakFacePolicy.EAST)));
    }

    @Test
    void a_buried_block_falls_back_to_the_dominant_axis() {
        // Nothing is exposed — the block is inside the mass. There is no honest face, so
        // name the one the player is nearest to, which is what Meteor's getDirection does.
        assertEquals(BreakFacePolicy.EAST, BreakFacePolicy.face(3.0, 0.5, 1.0, buried()));
        assertEquals(BreakFacePolicy.SOUTH, BreakFacePolicy.face(1.0, 0.5, 3.0, buried()));
        assertEquals(BreakFacePolicy.WEST, BreakFacePolicy.face(-3.0, 0.5, 1.0, buried()));
        assertEquals(BreakFacePolicy.NORTH, BreakFacePolicy.face(1.0, 0.5, -3.0, buried()));
    }

    @Test
    void the_eye_above_a_buried_block_names_its_roof() {
        assertEquals(BreakFacePolicy.UP, BreakFacePolicy.face(0.2, 2.5, 0.1, buried()));
        assertEquals(BreakFacePolicy.DOWN, BreakFacePolicy.face(0.2, -2.5, 0.1, buried()));
    }

    @Test
    void a_tie_resolves_to_the_lower_face_index() {
        // Exactly on the diagonal. Which of the two is "right" is arbitrary; that the same
        // input always yields the same face is not — a face that flickers between two values
        // on consecutive ticks is a packet stream no mouse produces.
        int first = BreakFacePolicy.face(2.0, 0.0, 2.0, exposed(BreakFacePolicy.SOUTH, BreakFacePolicy.EAST));
        assertEquals(BreakFacePolicy.SOUTH, first);
        assertEquals(first, BreakFacePolicy.face(2.0, 0.0, 2.0, exposed(BreakFacePolicy.SOUTH, BreakFacePolicy.EAST)));
    }

    @Test
    void a_missing_exposure_array_is_read_as_buried() {
        assertEquals(BreakFacePolicy.EAST, BreakFacePolicy.face(3.0, 0.0, 0.0, null));
        assertEquals(BreakFacePolicy.EAST, BreakFacePolicy.face(3.0, 0.0, 0.0, new boolean[2]));
    }

    @Test
    void an_eye_exactly_on_the_block_centre_still_names_a_face() {
        // Degenerate but reachable: the player's own feet block. Every dot product is zero,
        // and returning "no face" is not an option the packet has.
        int f = BreakFacePolicy.face(0.0, 0.0, 0.0, buried());
        assertEquals(BreakFacePolicy.DOWN, f);
    }

    @Test
    void face_indices_match_minecraft_direction_ordinals() {
        // The policy is pure and never imports Direction, but the int it returns is handed
        // straight to Direction.values()[i] by the runtime. Nothing else checks that, and a
        // silent reordering upstream would ship a client that mines with the wrong face on
        // every packet.
        assertEquals(Direction.DOWN.ordinal(), BreakFacePolicy.DOWN);
        assertEquals(Direction.UP.ordinal(), BreakFacePolicy.UP);
        assertEquals(Direction.NORTH.ordinal(), BreakFacePolicy.NORTH);
        assertEquals(Direction.SOUTH.ordinal(), BreakFacePolicy.SOUTH);
        assertEquals(Direction.WEST.ordinal(), BreakFacePolicy.WEST);
        assertEquals(Direction.EAST.ordinal(), BreakFacePolicy.EAST);

        // ...and the step table the dot products are taken against.
        for (Direction d : Direction.values()) {
            int i = d.ordinal();
            assertEquals(d.getStepX(), BreakFacePolicy.stepX(i), "stepX " + d);
            assertEquals(d.getStepY(), BreakFacePolicy.stepY(i), "stepY " + d);
            assertEquals(d.getStepZ(), BreakFacePolicy.stepZ(i), "stepZ " + d);
        }
    }
}
