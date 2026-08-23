package ru.smole.addon.proxy.detached;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SessionFileTest {

    private static SessionFile.Handle handle(int controlPort) {
        return new SessionFile.Handle(4242L, controlPort, "cafebabe", "0.0.0.0", 25566, "hothawk.net", 1724457600000L);
    }

    @Test
    void a_handle_survives_the_round_trip(@TempDir Path dir) throws Exception {
        SessionFile.write(dir, handle(50000));

        assertEquals(handle(50000), SessionFile.read(dir).orElseThrow());
    }

    @Test
    void an_absent_or_damaged_file_reads_as_nothing(@TempDir Path dir) throws Exception {
        assertTrue(SessionFile.read(dir).isEmpty());

        Files.createDirectories(dir);
        Files.writeString(SessionFile.file(dir), "controlPort=not-a-number\n");
        assertTrue(SessionFile.read(dir).isEmpty());

        // Numeric fields intact, but missing a string key (e.g., truncated write)
        Files.writeString(SessionFile.file(dir),
            "pid=4242\ncontrolPort=50000\nbindPort=25566\nstartedAt=1724457600000\n");
        assertTrue(SessionFile.read(dir).isEmpty());
    }

    /** The only honest liveness test is whether the control port still answers. */
    @Test
    void a_port_that_answers_is_alive_and_one_that_does_not_is_stale() throws Exception {
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            assertTrue(SessionFile.alive(handle(listener.getLocalPort())));
        }

        int closedPort;
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            closedPort = probe.getLocalPort();
        }
        assertFalse(SessionFile.alive(handle(closedPort)));
    }

    /**
     * The token in this file is the whole of the control channel's access control: another
     * account on the same machine that can read it can swap or stop somebody's session.
     */
    @Test
    void the_token_is_not_left_readable_to_every_account_on_the_machine(@TempDir Path dir) throws Exception {
        assumeTrue(Files.getFileStore(dir).supportsFileAttributeView(PosixFileAttributeView.class),
            "this filesystem has no POSIX permissions to narrow");

        SessionFile.write(dir, handle(50000));

        assertEquals("rw-------",
            PosixFilePermissions.toString(Files.getPosixFilePermissions(SessionFile.file(dir))));
    }

    @Test
    void deleting_leaves_no_file_behind(@TempDir Path dir) throws Exception {
        SessionFile.write(dir, handle(50000));
        SessionFile.delete(dir);

        assertTrue(SessionFile.read(dir).isEmpty());
        assertFalse(Files.exists(SessionFile.file(dir)));
    }
}
