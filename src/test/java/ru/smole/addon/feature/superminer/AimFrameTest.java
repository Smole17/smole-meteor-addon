package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The view vector for an angle pair, so the break gates can measure the aim the SERVER was
 * given rather than the camera the human left behind.
 *
 * <p>Mirrors {@code Entity.calculateViewVector}: Minecraft's yaw grows clockwise from due
 * +Z, and its pitch grows DOWNWARD, which is why both x and y carry a minus sign.
 */
class AimFrameTest {

    private static final double EPS = 1e-9;

    @Test
    void zero_zero_looks_down_positive_z() {
        AimFrame.View v = AimFrame.viewVector(0f, 0f);
        assertEquals(0.0, v.x(), EPS);
        assertEquals(0.0, v.y(), EPS);
        assertEquals(1.0, v.z(), EPS);
    }

    @Test
    void minus_ninety_yaw_looks_down_positive_x() {
        AimFrame.View v = AimFrame.viewVector(-90f, 0f);
        assertEquals(1.0, v.x(), EPS);
        assertEquals(0.0, v.y(), EPS);
        assertEquals(0.0, v.z(), EPS);
    }

    @Test
    void negative_pitch_looks_up() {
        AimFrame.View v = AimFrame.viewVector(0f, -90f);
        assertEquals(0.0, v.x(), EPS);
        assertEquals(1.0, v.y(), EPS);
        assertEquals(0.0, v.z(), EPS);
    }

    @Test
    void positive_pitch_looks_down() {
        AimFrame.View v = AimFrame.viewVector(0f, 90f);
        assertEquals(0.0, v.x(), EPS);
        assertEquals(-1.0, v.y(), EPS);
        assertEquals(0.0, v.z(), EPS);
    }

    @Test
    void the_vector_is_always_unit_length() {
        float[][] pairs = {{0f, 0f}, {37f, -12f}, {-145f, 63f}, {179.9f, 89.9f}, {720f, -45f}};
        for (float[] p : pairs) {
            AimFrame.View v = AimFrame.viewVector(p[0], p[1]);
            double len = Math.sqrt(v.x() * v.x() + v.y() * v.y() + v.z() * v.z());
            assertEquals(1.0, len, 1e-9, "yaw " + p[0] + " pitch " + p[1]);
        }
    }

    @Test
    void yaw_wraps_a_full_turn() {
        AimFrame.View a = AimFrame.viewVector(30f, 10f);
        AimFrame.View b = AimFrame.viewVector(30f + 360f, 10f);
        assertEquals(a.x(), b.x(), 1e-6);
        assertEquals(a.y(), b.y(), 1e-6);
        assertEquals(a.z(), b.z(), 1e-6);
    }

    @Test
    void it_feeds_the_cone_gate_the_same_answer_a_hand_computed_bearing_gives() {
        // Looking due +Z, level. A block straight ahead is 0 degrees off; one square to the
        // right is 90. This is the composition the break gate actually performs.
        AimFrame.View v = AimFrame.viewVector(0f, 0f);
        assertEquals(0.0,
            BreakAimConePolicy.offAxisDeg(v.x(), v.y(), v.z(), 0, 0, 5), 1e-6);
        assertEquals(90.0,
            BreakAimConePolicy.offAxisDeg(v.x(), v.y(), v.z(), 5, 0, 0), 1e-6);
    }
}
