package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.smole.addon.feature.superminer.runtime.ServerAim;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The one answer to "where is this client aiming, as the server sees it".
 *
 * <p>The fallback is a parameter rather than a read of {@code mc.player} so the class
 * carries no Minecraft dependency and the Client path is provably the old one: inactive
 * means "hand back exactly what the caller already had".
 */
class ServerAimTest {

    @BeforeEach
    void clear() {
        ServerAim.release();
    }

    @Test
    @DisplayName("inactive hands back the caller's own rotation, unchanged")
    void inactiveIsTheIdentity() {
        assertFalse(ServerAim.active());
        assertEquals(137.5f, ServerAim.yaw(137.5f), 1e-6);
        assertEquals(-42f, ServerAim.pitch(-42f), 1e-6);
    }

    @Test
    @DisplayName("a published aim overrides the fallback until it is released")
    void publishedAimWins() {
        ServerAim.publish(90f, 30f);

        assertTrue(ServerAim.active());
        assertEquals(90f, ServerAim.yaw(137.5f), 1e-6);
        assertEquals(30f, ServerAim.pitch(-42f), 1e-6);

        ServerAim.release();

        assertFalse(ServerAim.active());
        assertEquals(137.5f, ServerAim.yaw(137.5f), 1e-6);
    }

    @Test
    @DisplayName("a non-finite aim is refused rather than shipped to the server")
    void garbageNeverBecomesAPacket() {
        // AimSafety.isWritable already refuses these before mc.player is written; the same
        // bar applies here, because in Silent this value IS the packet.
        ServerAim.publish(Float.NaN, 0f);
        assertFalse(ServerAim.active());

        ServerAim.publish(0f, Float.POSITIVE_INFINITY);
        assertFalse(ServerAim.active());
    }

    @Test
    @DisplayName("a refused publish leaves the previous aim standing")
    void garbageDoesNotClobberAGoodAim() {
        ServerAim.publish(12f, 3f);
        ServerAim.publish(Float.NaN, Float.NaN);

        assertTrue(ServerAim.active());
        assertEquals(12f, ServerAim.yaw(0f), 1e-6);
        assertEquals(3f, ServerAim.pitch(0f), 1e-6);
    }
}
