package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins the one property MoveFix exists for: what the client actually walks equals what the
 * server reconstructs from the rotation we sent and the keys we pressed.
 *
 * <p>{@link #world} is vanilla's own transform, copied from
 * {@code LivingEntity.getInputVector}: world = (x·cos − z·sin, z·cos + x·sin) at the yaw
 * being used. The tests compare our rotated input under the CAMERA's yaw against the raw
 * input under the SILENT yaw — the two things that must not diverge.
 */
class MoveFixPolicyTest {

    private static float[] world(float strafe, float forward, float yaw) {
        float sin = (float) Math.sin(Math.toRadians(yaw));
        float cos = (float) Math.cos(Math.toRadians(yaw));
        return new float[]{strafe * cos - forward * sin, forward * cos + strafe * sin};
    }

    @Test
    @DisplayName("an unrotated input is handed back untouched")
    void zeroDeltaIsTheIdentity() {
        MoveFixPolicy.Move m = MoveFixPolicy.rotate(0.3f, 1f, 42f, 42f);
        assertEquals(0.3f, m.strafe(), 1e-6);
        assertEquals(1f, m.forward(), 1e-6);
    }

    @Test
    @DisplayName("standing still stays standing still")
    void noInputStaysNoInput() {
        MoveFixPolicy.Move m = MoveFixPolicy.rotate(0f, 0f, 123f, 0f);
        assertEquals(0f, m.strafe(), 1e-6);
        assertEquals(0f, m.forward(), 1e-6);
    }

    @Test
    @DisplayName("walking forward under a free camera goes where the server thinks it goes")
    void forwardMatchesTheServersReconstruction() {
        float[] cameraYaws = {0f, 37f, -128f, 359f};
        float[] silentYaws = {0f, 90f, 180f, -73f};

        for (float camera : cameraYaws) {
            for (float silent : silentYaws) {
                MoveFixPolicy.Move m = MoveFixPolicy.rotate(0f, 1f, silent, camera);
                float[] walked = world(m.strafe(), m.forward(), camera);
                float[] expected = world(0f, 1f, silent);

                assertEquals(expected[0], walked[0], 1e-4,
                    "x, camera=" + camera + " silent=" + silent);
                assertEquals(expected[1], walked[1], 1e-4,
                    "z, camera=" + camera + " silent=" + silent);
            }
        }
    }

    @Test
    @DisplayName("the server's yaw leads — the operand order is server minus client")
    void serverYawIsTheMinuend() {
        // Concrete angles, not the serverYaw - clientYaw formula under test: camera facing
        // 0, aim silently held at 90. expected comes only from the silent yaw, walked only
        // from rotate()'s output evaluated at the camera yaw — so if rotate ever computed
        // clientYaw - serverYaw instead, sin(-90) flips sign against sin(90) and this walks
        // the opposite way (strafe +1 instead of -1), failing outright rather than by 1e-4.
        MoveFixPolicy.Move m = MoveFixPolicy.rotate(0f, 1f, 90f, 0f);
        float[] walked = world(m.strafe(), m.forward(), 0f);
        float[] expected = world(0f, 1f, 90f);

        assertEquals(expected[0], walked[0], 1e-4);
        assertEquals(expected[1], walked[1], 1e-4);
    }

    @Test
    @DisplayName("a strafe is preserved as faithfully as a forward")
    void diagonalsSurviveTheRotation() {
        MoveFixPolicy.Move m = MoveFixPolicy.rotate(1f, 1f, 55f, 10f);
        float[] walked = world(m.strafe(), m.forward(), 10f);
        float[] expected = world(1f, 1f, 55f);

        assertEquals(expected[0], walked[0], 1e-4);
        assertEquals(expected[1], walked[1], 1e-4);
    }

    @Test
    @DisplayName("rotating does not change how fast you go")
    void lengthIsPreserved() {
        MoveFixPolicy.Move m = MoveFixPolicy.rotate(0.6f, 0.8f, 137f, 0f);
        double before = Math.hypot(0.6f, 0.8f);
        double after = Math.hypot(m.strafe(), m.forward());
        assertEquals(before, after, 1e-4);
    }
}
