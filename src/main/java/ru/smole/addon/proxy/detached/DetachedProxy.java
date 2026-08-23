package ru.smole.addon.proxy.detached;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.loader.api.FabricLoader;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.proxy.ClientId;
import ru.smole.addon.proxy.ProxyServer;
import ru.smole.addon.proxy.ProxyState;
import ru.smole.addon.proxy.SessionListener;

/**
 * The module's half of detached mode: find the proxy that is already running, or start one
 * that will outlive this game. The child is launched with this game's own classpath plus the
 * addon jar — the mod is loaded by fabric-loader and is not on the system classpath — and its
 * output is never inherited, so nothing ties it to the process that spawned it.
 */
public final class DetachedProxy implements Closeable {

    private static final String MAIN_CLASS = "ru.smole.addon.proxy.detached.DetachedProxyMain";
    /** How long the child gets to bind its port and write the file that says so. */
    private static final long START_TIMEOUT_MS = 10_000;

    private final ControlClient control;
    private final SessionFile.Handle handle;
    /**
     * The HUD asks {@link #state()} every frame; a status round trip to the child would stall
     * the render thread for as long as {@code ControlClient} is willing to wait for an answer.
     * So the channel is asked for a snapshot exactly once, when this object is built, and every
     * event the child sends afterward folds into this snapshot instead — the same shape
     * {@code ProxyServer.tracking} uses to keep the in-process path's own state lock-free.
     */
    private final AtomicReference<ProxyState> state;
    /**
     * Set before a shutdown this side asked for. {@link ControlClient}'s reader thread calls
     * its {@code onLost} for every way the channel can end, including the ones {@link #quit()}
     * and {@link #close()} cause on purpose — this flag is what keeps a deliberate shutdown
     * from also being reported as the child dying unexpectedly.
     */
    private final AtomicBoolean quitting;

    private DetachedProxy(ControlClient control, SessionFile.Handle handle,
        AtomicReference<ProxyState> state, AtomicBoolean quitting) {
        this.control = control;
        this.handle = handle;
        this.state = state;
        this.quitting = quitting;
    }

    public static DetachedProxy adopt(Path directory, SessionListener listener, Runnable onLost) throws IOException {
        SessionFile.Handle handle = SessionFile.read(directory)
            .orElseThrow(() -> new IOException("no detached proxy is recorded here"));
        if (!SessionFile.alive(handle)) {
            SessionFile.delete(directory);
            throw new IOException("the recorded detached proxy is gone");
        }
        return attach(handle, listener, onLost);
    }

    public static DetachedProxy launch(ProxyServer.Settings settings, int idleMinutes, Path directory,
        SessionListener listener, Runnable onLost) throws IOException {

        Files.createDirectories(directory);
        SessionFile.delete(directory);
        IdTables.write(directory, IdTables.resolveEverythingVia());

        ProcessBuilder builder = new ProcessBuilder(List.of(
            javaBinary(), "-cp", classpath(), MAIN_CLASS,
            settings.bindAddress(), Integer.toString(settings.bindPort()), settings.serverAddress(),
            Integer.toString(idleMinutes), directory.toString()));
        builder.redirectErrorStream(true);
        builder.redirectOutput(directory.resolve("proxy.log").toFile());
        Process child = builder.start();

        // A live child with nobody able to reach it is worse than none: it goes on holding
        // the bind port and the account's connection while the module reports that enabling
        // failed. So every way out of this method past here — the deadline, the child dying
        // on its own, or attach() itself failing once the file finally does check out — kills
        // the process before it throws.
        try {
            long deadline = System.currentTimeMillis() + START_TIMEOUT_MS;
            while (System.currentTimeMillis() < deadline) {
                Optional<SessionFile.Handle> handle = SessionFile.read(directory);
                if (handle.isPresent() && SessionFile.alive(handle.get())) {
                    return attach(handle.get(), listener, onLost);
                }
                if (!child.isAlive()) break;
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        } catch (IOException e) {
            child.destroy();
            throw e;
        }

        child.destroy();
        throw new IOException("the detached proxy did not come up: " + tail(directory.resolve("proxy.log")));
    }

    /**
     * Connects the control channel and takes the one status snapshot this class will ever ask
     * for; {@link #state} lives off the events that follow from there.
     */
    private static DetachedProxy attach(SessionFile.Handle handle, SessionListener listener, Runnable onLost)
        throws IOException {

        AtomicReference<ProxyState> state = new AtomicReference<>(ProxyState.OFF);
        AtomicBoolean quitting = new AtomicBoolean();
        ControlClient control = ControlClient.connect(handle.controlPort(), handle.token(),
            tracking(listener, state), () -> {
                if (!quitting.get()) onLost.run();
            });

        try {
            state.set(control.status());
        } catch (IOException e) {
            control.close();
            throw e;
        }

        return new DetachedProxy(control, handle, state, quitting);
    }

    /**
     * Wraps the module's listener the way {@code ProxyServer.tracking} wraps its own: a join,
     * a leave and a handover all change what {@link #state()} would report, so each is folded
     * into the snapshot on its way to the delegate. A session ending does not — the in-process
     * path does not fold that one either, since what a listener hears about an ended session is
     * just the reason, not a fact the snapshot needs to remember.
     */
    private static SessionListener tracking(SessionListener delegate, AtomicReference<ProxyState> state) {
        return new SessionListener() {
            @Override
            public void onClientJoined(ClientId client) {
                state.updateAndGet(previous -> previous.withClient(client, true));
                delegate.onClientJoined(client);
            }

            @Override
            public void onClientLeft(ClientId client) {
                state.updateAndGet(previous -> previous.withClient(client, false));
                delegate.onClientLeft(client);
            }

            @Override
            public void onControlChanged(ClientId active) {
                state.updateAndGet(previous -> previous.withActive(active));
                delegate.onControlChanged(active);
            }

            @Override
            public void onSessionEnded(String reason) {
                delegate.onSessionEnded(reason);
            }
        };
    }

    public ProxyState state() {
        return state.get();
    }

    public void swap() throws IOException {
        control.swap();
    }

    public boolean stop() throws IOException {
        return control.stop();
    }

    public String serverAddress() {
        return handle.serverAddress();
    }

    public void quit() {
        quitting.set(true);
        control.quit();
        control.close();
    }

    @Override
    public void close() {
        quitting.set(true);
        control.close();
    }

    private static String javaBinary() {
        return ProcessHandle.current().info().command()
            .orElse(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    }

    private static String classpath() {
        StringBuilder path = new StringBuilder(System.getProperty("java.class.path"));
        FabricLoader.getInstance().getModContainer("smole-meteor-addon")
            .ifPresent(container -> container.getOrigin().getPaths()
                .forEach(jar -> path.append(java.io.File.pathSeparator).append(jar)));
        return path.toString();
    }

    private static String tail(Path log) {
        try {
            List<String> lines = Files.readAllLines(log);
            return String.join(" | ", lines.subList(Math.max(0, lines.size() - 3), lines.size()));
        } catch (IOException e) {
            SmoleAddon.LOG.warn("DualClient: the detached proxy left no log at {}", log);
            return "no log";
        }
    }
}
