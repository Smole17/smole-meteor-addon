package ru.smole.addon.proxy.detached;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.smole.addon.proxy.SessionListener;

class DetachedProxyMainTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void arguments_survive_the_command_line() {
        DetachedProxyMain.Args args = DetachedProxyMain.parse(
            new String[] {"0.0.0.0", "25566", "hothawk.net", "30", "/tmp/dualclient"});

        assertEquals("0.0.0.0", args.bindAddress());
        assertEquals(25566, args.bindPort());
        assertEquals("hothawk.net", args.serverAddress());
        assertEquals(30, args.idleMinutes());
        assertEquals(Path.of("/tmp/dualclient"), args.directory());
    }

    @Test
    void starting_leaves_a_session_file_a_control_channel_answers(@TempDir Path dir) throws Exception {
        int port = freePort();
        try (DetachedProxyMain.Running running = DetachedProxyMain.start(
            new DetachedProxyMain.Args("127.0.0.1", port, "example.invalid", 0, dir))) {

            SessionFile.Handle handle = SessionFile.read(dir).orElseThrow();
            assertEquals(port, handle.bindPort());
            assertTrue(SessionFile.alive(handle));

            try (ControlClient client = ControlClient.connect(
                handle.controlPort(), handle.token(), SessionListener.NONE, () -> { })) {

                assertEquals("example.invalid", client.status().serverAddress());
                assertTrue(client.status().listening());
            }
        }

        assertTrue(SessionFile.read(dir).isEmpty(), "the session file outlived the proxy");
    }

    private static int freePort() throws Exception {
        try (java.net.ServerSocket probe =
            new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            return probe.getLocalPort();
        }
    }
}
