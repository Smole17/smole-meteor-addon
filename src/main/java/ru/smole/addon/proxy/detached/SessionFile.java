package ru.smole.addon.proxy.detached;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Optional;
import java.util.Properties;

/**
 * How a module finds the proxy it left running. Written by the child once its listener is up
 * and deleted on the way out, so a file that is still there and whose control port still
 * answers is the one thing that says "adopt me instead of starting another one".
 */
final class SessionFile {

    private static final String NAME = "session.properties";
    /** Long enough for a loopback connect to be conclusive, short enough not to stall a toggle. */
    private static final int PROBE_TIMEOUT_MS = 500;

    record Handle(long pid, int controlPort, String token, String bindAddress, int bindPort,
        String serverAddress, long startedAt) {
    }

    private SessionFile() {
    }

    static Path file(Path directory) {
        return directory.resolve(NAME);
    }

    static void write(Path directory, Handle handle) throws IOException {
        Properties properties = new Properties();
        properties.setProperty("pid", Long.toString(handle.pid()));
        properties.setProperty("controlPort", Integer.toString(handle.controlPort()));
        properties.setProperty("token", handle.token());
        properties.setProperty("bindAddress", handle.bindAddress());
        properties.setProperty("bindPort", Integer.toString(handle.bindPort()));
        properties.setProperty("serverAddress", handle.serverAddress());
        properties.setProperty("startedAt", Long.toString(handle.startedAt()));

        Files.createDirectories(directory);
        Path path = file(directory);
        Files.deleteIfExists(path);
        createOwnerOnly(path);
        try (OutputStream out = Files.newOutputStream(path)) {
            properties.store(out, "DualClient detached proxy");
        }
    }

    /**
     * The token in here is the whole of the control channel's access control, so it is not
     * something every account on the machine gets to read. The mode is set as the file is
     * created rather than after the token is in it, and a store with no POSIX view still gets
     * its file — losing the session is worse than a file another local user could read.
     */
    private static void createOwnerOnly(Path path) throws IOException {
        try {
            Files.createFile(path, PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rw-------")));
        } catch (UnsupportedOperationException e) {
            Files.createFile(path);
        }
    }

    static Optional<Handle> read(Path directory) {
        Path path = file(directory);
        if (!Files.isRegularFile(path)) return Optional.empty();

        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(path)) {
            properties.load(in);
            return Optional.of(new Handle(
                Long.parseLong(properties.getProperty("pid")),
                Integer.parseInt(properties.getProperty("controlPort")),
                Optional.ofNullable(properties.getProperty("token")).orElseThrow(),
                Optional.ofNullable(properties.getProperty("bindAddress")).orElseThrow(),
                Integer.parseInt(properties.getProperty("bindPort")),
                Optional.ofNullable(properties.getProperty("serverAddress")).orElseThrow(),
                Long.parseLong(properties.getProperty("startedAt"))));
        } catch (IOException | RuntimeException e) {
            // a half-written or hand-edited file is the same as no file: start fresh
            return Optional.empty();
        }
    }

    static void delete(Path directory) {
        try {
            Files.deleteIfExists(file(directory));
        } catch (IOException ignored) {
            // a file that cannot be deleted is caught on the next read, which probes the port
        }
    }

    /**
     * A pid can be reused and a process can be alive without its listener, so liveness is
     * asked of the control port itself.
     */
    static boolean alive(Handle handle) {
        try (Socket probe = new Socket()) {
            probe.connect(new InetSocketAddress(java.net.InetAddress.getLoopbackAddress(),
                handle.controlPort()), PROBE_TIMEOUT_MS);
            return true;
        } catch (IOException e) {
            return false;
        }
    }
}
