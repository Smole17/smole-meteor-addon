package ru.smole.addon.proxy.detached;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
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
    /**
     * The child has no launcher to hand it a logging configuration, and log4j2's own default
     * drops everything below ERROR — which is every line the child writes about starting, going
     * idle and shutting down, and so the whole of what {@code proxy.log} is for. The file this
     * names ships in the addon jar, which the classpath below already carries.
     */
    private static final String LOG_CONFIG = "-Dlog4j.configurationFile=classpath:dualclient-log4j2.xml";
    /** How long the child gets to bind its port and write the file that says so. */
    private static final long START_TIMEOUT_MS = 10_000;

    private final ControlClient control;
    private final SessionFile.Handle handle;
    /**
     * The HUD asks {@link #state()} every frame; a status round trip to the child would stall
     * the render thread for as long as {@code ControlClient} is willing to wait for an answer.
     * So {@link #state()} never asks the channel anything: the events the child sends fold into
     * this snapshot instead — the same shape {@code ProxyServer.tracking} uses to keep the
     * in-process path's own state lock-free — and the two status answers that do get folded in
     * (one at attach, one per session start) are asked for off the render thread.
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
        clearStaleSession(directory);
        IdTables.write(directory, IdTables.resolveEverythingVia());

        ProcessBuilder builder = new ProcessBuilder(command(settings, idleMinutes, directory, classpath()));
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
        throw new IOException("the detached proxy did not come up: " + cause(directory.resolve("proxy.log")));
    }

    /**
     * {@code adopt} fails for reasons that have nothing to do with the child being dead — a
     * token that stopped matching after a port was reused, or a child that is alive but will
     * not answer — and the module falls through to {@code launch} for every one of them.
     * Deleting the file on the way in would strand a child that is still holding the bind port
     * and the account's upstream link, with nothing left on disk naming it.
     */
    static void clearStaleSession(Path directory) throws IOException {
        Optional<SessionFile.Handle> recorded = SessionFile.read(directory);
        if (recorded.isPresent() && SessionFile.alive(recorded.get())) {
            SessionFile.Handle running = recorded.get();
            throw new IOException("a detached proxy is already running on "
                + running.bindAddress() + ":" + running.bindPort() + ", stop it before starting another");
        }
        SessionFile.delete(directory);
    }

    static List<String> command(ProxyServer.Settings settings, int idleMinutes, Path directory, String classpath) {
        return List.of(javaBinary(), "-cp", classpath, LOG_CONFIG, MAIN_CLASS,
            settings.bindAddress(), Integer.toString(settings.bindPort()), settings.serverAddress(),
            Integer.toString(idleMinutes), directory.toString());
    }

    /**
     * Connects the control channel and takes the one status snapshot this class will ever ask
     * for; {@link #state} lives off the events that follow from there.
     */
    private static DetachedProxy attach(SessionFile.Handle handle, SessionListener listener, Runnable onLost)
        throws IOException {

        AtomicReference<ProxyState> state = new AtomicReference<>(ProxyState.OFF);
        AtomicBoolean quitting = new AtomicBoolean();
        // The tracking listener needs the very channel it is being attached to, so it reads it
        // out of a holder that is filled in as soon as connect returns.
        AtomicReference<ControlClient> channel = new AtomicReference<>();
        ControlClient control = ControlClient.connect(handle.controlPort(), handle.token(),
            tracking(listener, state, channel), () -> {
                if (!quitting.get()) onLost.run();
            });
        channel.set(control);

        try {
            state.set(control.status());
        } catch (IOException e) {
            control.close();
            throw e;
        }

        return new DetachedProxy(control, handle, state, quitting);
    }

    /**
     * Wraps the module's listener the way {@code ProxyServer.tracking} wraps its own: a join, a
     * leave, a handover and the end of a session all change what {@link #state()} would report,
     * so each is folded into the snapshot on its way to the delegate. The in-process path folds
     * the ending in {@code ProxyServer.runSession}'s {@code finally} instead, which is not a
     * listener call and so never crosses the channel — without this the HUD would go on naming
     * clients that left with a session that a {@code stop}, or a server restart, already ended.
     */
    private static SessionListener tracking(SessionListener delegate, AtomicReference<ProxyState> state,
        AtomicReference<ControlClient> channel) {
        return new SessionListener() {
            @Override
            public void onClientJoined(ClientId client) {
                state.updateAndGet(previous -> previous.withClient(client, true));
                refreshSession(channel, state);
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
                state.updateAndGet(previous ->
                    previous.listening() ? ProxyState.listening(previous.serverAddress()) : previous);
                delegate.onSessionEnded(reason);
            }
        };
    }

    /**
     * The nickname and the moment a session started ride on a status answer and on nothing
     * else, and the module asks for one exactly once, at attach — so a session that begins
     * later would leave the HUD with an empty name and an uptime frozen at zero. This runs on
     * its own thread because its caller is the channel's reader thread, and that thread is the
     * one that would have to deliver the answer it was waiting for.
     */
    private static void refreshSession(AtomicReference<ControlClient> channel, AtomicReference<ProxyState> state) {
        ControlClient control = channel.get();
        if (control == null) return;
        Thread.ofVirtual().name("dualclient-session-refresh").start(() -> {
            try {
                ProxyState fresh = control.status();
                // Only the session's own fields: events that landed while this answer was in
                // flight know better than it does who is online and who has control.
                state.updateAndGet(previous -> previous.withSession(fresh.nickname(), fresh.startedAtMillis()));
            } catch (IOException e) {
                SmoleAddon.LOG.debug("DualClient: the detached proxy would not say who joined", e);
            }
        });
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

    /**
     * The child adopted here was launched with whatever bind setting was in force then, which
     * need not be the one the module holds now — so the module has to be able to say which
     * address the pair is actually expected to connect to.
     */
    public String bindAddress() {
        return handle.bindAddress();
    }

    public int bindPort() {
        return handle.bindPort();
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

    /**
     * What to put in front of the user when the child never came up. A child that died on an
     * uncaught exception ends its log with the outermost stack frames, which say nothing about
     * why — so the throwable's own line is preferred, and only a log with no throwable in it
     * falls back to what it opens with.
     */
    static String cause(Path log) {
        try {
            List<String> lines = Files.readAllLines(log);
            String opening = lines.stream()
                .filter(line -> !line.isBlank())
                .limit(3)
                .collect(Collectors.joining(" | "));
            return lines.stream()
                .filter(line -> line.contains("Exception") || line.contains("Error"))
                .findFirst()
                .orElse(opening.isBlank() ? "an empty log" : opening);
        } catch (IOException e) {
            SmoleAddon.LOG.warn("DualClient: the detached proxy left no log at {}", log);
            return "no log";
        }
    }
}
