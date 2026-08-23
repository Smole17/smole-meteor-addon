package ru.smole.addon.proxy.detached;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.proxy.ClientId;
import ru.smole.addon.proxy.ProxyServer;
import ru.smole.addon.proxy.ProxyState;
import ru.smole.addon.proxy.SessionListener;

/**
 * The proxy with no game around it. Everything the module does in-process happens here as
 * well — the same {@link ProxyServer}, the same pairing — with a control channel in place of
 * the module's own method calls, and the game's registries booted by hand because nothing
 * else in this process will.
 */
public final class DetachedProxyMain {

    record Args(String bindAddress, int bindPort, String serverAddress, int idleMinutes, Path directory) {
    }

    record Running(ProxyServer proxy, ControlServer control, Path directory, CountDownLatch done)
        implements Closeable {

        void awaitShutdown() throws InterruptedException {
            done.await();
        }

        @Override
        public void close() {
            // Nobody is watching this process; proxy.log is the only place a shutdown — asked
            // for, gone idle, or the JVM being killed — leaves a trace anyone can read later.
            SmoleAddon.LOG.info("DualClient: the detached proxy is shutting down");
            control.close();
            proxy.close();
            SessionFile.delete(directory);
            done.countDown();
        }
    }

    private DetachedProxyMain() {
    }

    public static void main(String[] argv) throws Exception {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();

        Running running = start(parse(argv));
        Runtime.getRuntime().addShutdownHook(new Thread(running::close));
        running.awaitShutdown();
    }

    static Args parse(String[] argv) {
        if (argv.length != 5) {
            throw new IllegalArgumentException(
                "usage: <bindAddress> <bindPort> <serverAddress> <idleMinutes> <directory>");
        }
        return new Args(argv[0], Integer.parseInt(argv[1]), argv[2], Integer.parseInt(argv[3]), Path.of(argv[4]));
    }

    /**
     * The control server is built first and reads the proxy out of a holder, because the two
     * need each other: the proxy's listener broadcasts into the channel, and the channel's
     * commands drive the proxy. Only one {@link ProxyServer} is ever constructed — a second
     * one would fight it for the port.
     */
    static Running start(Args args) throws IOException {
        AtomicLong lastSeen = new AtomicLong(System.currentTimeMillis());
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<ProxyServer> proxy = new AtomicReference<>();
        AtomicReference<Running> running = new AtomicReference<>();

        String token = HexFormat.of().formatHex(randomBytes());
        ControlServer control = ControlServer.start(token, new ControlServer.Target() {
            @Override
            public ProxyState state() {
                ProxyServer server = proxy.get();
                return server == null ? ProxyState.OFF : server.state();
            }

            @Override
            public void swap() {
                ProxyServer server = proxy.get();
                if (server != null) server.requestSwap();
            }

            @Override
            public boolean stop() {
                ProxyServer server = proxy.get();
                return server != null && server.requestStop();
            }

            @Override
            public void quit() {
                Running current = running.get();
                if (current != null) current.close();
            }
        });

        // Past this point two ports are bound. Either bind below or the file write can still
        // fail, and a bound proxy nobody wrote a session file for is one nothing can ever find
        // again — so a failure here has to close what got opened, not just propagate.
        try {
            ProxyServer server = new ProxyServer(
                new ProxyServer.Settings(args.bindAddress(), args.bindPort(), args.serverAddress()),
                broadcasting(control, lastSeen),
                version -> IdTables.read(args.directory(), version));
            proxy.set(server);
            server.start();

            Running started = new Running(server, control, args.directory(), done);
            running.set(started);
            SessionFile.write(args.directory(), new SessionFile.Handle(
                ProcessHandle.current().pid(), control.port(), token,
                args.bindAddress(), args.bindPort(), args.serverAddress(), System.currentTimeMillis()));

            if (args.idleMinutes() > 0) startIdleWatch(started, lastSeen, args.idleMinutes());
            SmoleAddon.LOG.info("DualClient: detached proxy listening on {}:{} → {}",
                args.bindAddress(), args.bindPort(), args.serverAddress());
            return started;
        } catch (IOException e) {
            control.close();
            ProxyServer server = proxy.get();
            if (server != null) server.close();
            throw e;
        }
    }

    /** Every session event the module would have heard in-process, put on the wire instead. */
    private static SessionListener broadcasting(ControlServer control, AtomicLong lastSeen) {
        return new SessionListener() {
            @Override
            public void onClientJoined(ClientId client) {
                lastSeen.set(System.currentTimeMillis());
                control.broadcast(new ControlProtocol.Event(ControlProtocol.Event.Kind.JOINED, client, ""));
            }

            @Override
            public void onClientLeft(ClientId client) {
                lastSeen.set(System.currentTimeMillis());
                control.broadcast(new ControlProtocol.Event(ControlProtocol.Event.Kind.LEFT, client, ""));
            }

            @Override
            public void onControlChanged(ClientId active) {
                control.broadcast(new ControlProtocol.Event(ControlProtocol.Event.Kind.CONTROL, active, ""));
            }

            @Override
            public void onSessionEnded(String reason) {
                control.broadcast(new ControlProtocol.Event(
                    ControlProtocol.Event.Kind.ENDED, ClientId.PRIMARY, reason));
            }
        };
    }

    /** Nobody is left to close this process, so it closes itself once nobody is using it. */
    private static void startIdleWatch(Running running, AtomicLong lastSeen, int idleMinutes) {
        long idleMillis = TimeUnit.MINUTES.toMillis(idleMinutes);
        Thread.ofVirtual().name("dualclient-idle-watch").start(() -> {
            try {
                while (true) {
                    Thread.sleep(TimeUnit.SECONDS.toMillis(30));
                    if (running.proxy().state().sessionRunning()) {
                        lastSeen.set(System.currentTimeMillis());
                        continue;
                    }
                    if (System.currentTimeMillis() - lastSeen.get() >= idleMillis) {
                        SmoleAddon.LOG.info("DualClient: no clients for {} minutes, the detached proxy is done",
                            idleMinutes);
                        running.close();
                        return;
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private static byte[] randomBytes() {
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        return bytes;
    }
}
