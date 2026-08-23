package ru.smole.addon.proxy;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;
import net.minecraft.SharedConstants;
import net.minecraft.client.multiplayer.resolver.ResolvedServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerNameResolver;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.handshake.ClientIntent;
import net.minecraft.network.protocol.handshake.ClientIntentionPacket;
import net.minecraft.network.protocol.handshake.HandshakePacketTypes;
import net.minecraft.network.protocol.login.ClientboundLoginDisconnectPacket;
import net.minecraft.network.protocol.login.LoginPacketTypes;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
import ru.smole.addon.SmoleAddon;

/**
 * The listener. Reads each connection's handshake, shuttles status pings straight to the
 * real server, pairs the two login connections, and hands the pair to {@link ProxySession}.
 */
public final class ProxyServer implements Closeable {

    public record Settings(String bindAddress, int bindPort, String serverAddress) {
    }

    private static final int CONNECT_TIMEOUT_MS = 10_000;
    /** How often the waiting primary's socket is checked for a hang-up. */
    private static final int PENDING_POLL_MS = 200;
    /** How long a pairing secondary waits for the primary's watcher thread to hand its stream back. */
    private static final long PARTNER_HANDOFF_TIMEOUT_MS = 2_000L;

    private final Settings settings;
    /** The caller's listener, with every event folded into {@link #state} on the way through. */
    private final SessionListener listener;
    private final ProtocolIds ids;
    private final Object pairingLock = new Object();

    private volatile ServerSocket socket;
    private volatile boolean closed;
    private volatile SessionController controller;
    /**
     * Read by the HUD and the command, written by four threads (both connection threads, the
     * waiting primary's watcher and the session thread), so every change is a compare-and-set
     * loop rather than a read of a volatile followed by a write that could lose a race.
     */
    private final AtomicReference<ProxyState> state = new AtomicReference<>(ProxyState.OFF);
    /** True from the moment a paired login hands off to {@link ProxySession} until that session ends. */
    private final AtomicBoolean sessionActive = new AtomicBoolean();
    /**
     * Ends a session that has not reached its controller yet. {@link ProxySession#connect}
     * runs the whole login sequence before there is anything to post a {@code StopRequest}
     * to, and for that stretch this hook is the only way to stop it. Published by
     * {@link #runSession} and cleared in its {@code finally}.
     */
    private volatile Runnable sessionAbort;
    private Pending pending;

    private record Pending(Socket socket, PushbackInputStream in, byte[] helloFrame, String nickname,
        AtomicBoolean paired, CountDownLatch watcherDone, AtomicBoolean dead) {
    }

    public ProxyServer(Settings settings, SessionListener listener) {
        this.settings = settings;
        this.listener = tracking(listener);
        this.ids = ProtocolIds.ofRunningVersion();
    }

    /**
     * Wraps the module's listener so every session event lands in the snapshot as well. A
     * handover and a mid-session departure are both decided inside the session, and this
     * listener is the only thing the session tells: without the fold the snapshot would go on
     * describing the pairing it was built from, however long the session then ran.
     */
    private SessionListener tracking(SessionListener delegate) {
        return new SessionListener() {
            @Override
            public void onClientJoined(ClientId client) {
                updateState(previous -> previous.withClient(client, true));
                delegate.onClientJoined(client);
            }

            @Override
            public void onClientLeft(ClientId client) {
                updateState(previous -> previous.withClient(client, false));
                delegate.onClientLeft(client);
            }

            @Override
            public void onControlChanged(ClientId active) {
                updateState(previous -> previous.withActive(active));
                delegate.onControlChanged(active);
            }

            @Override
            public void onSessionEnded(String reason) {
                delegate.onSessionEnded(reason);
            }
        };
    }

    /** The only writer of {@link #state}. Every change is a read-modify-write on the snapshot. */
    private void updateState(UnaryOperator<ProxyState> change) {
        state.updateAndGet(change);
    }

    /** Neither client of a refused pairing reached the server, whatever the snapshot said. */
    private void markBothOffline() {
        updateState(previous -> previous.withClient(ClientId.PRIMARY, false).withClient(ClientId.SECONDARY, false));
    }

    public void start() throws IOException {
        ServerSocket server = new ServerSocket();
        try {
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(settings.bindAddress(), settings.bindPort()));
        } catch (IOException e) {
            // A port already in use is the ordinary first-run mistake; an unbound socket left
            // behind on every failed enable is a file descriptor the process never gets back.
            closeQuietly(server);
            throw e;
        }
        socket = server;
        updateState(previous -> ProxyState.listening(settings.serverAddress()));

        Thread.ofVirtual().name("dualclient-accept").start(this::acceptLoop);
    }

    public void requestSwap() {
        SessionController current = controller;
        if (current != null) current.post(new SessionController.SwapRequest());
    }

    /**
     * Ends the current session and goes on listening for a fresh pair — a session ending is
     * not a module toggle.
     *
     * @return false when there was no session to end
     */
    public boolean requestStop() {
        return endSession();
    }

    public ProxyState state() {
        return state.get();
    }

    /**
     * Ends whatever session is in flight, leaving the listener bound. A running session is
     * asked to stop through its controller; one still inside its login sequence has no
     * controller yet, so the abort hook closes its client sockets instead.
     *
     * @return false when there was no session to end
     */
    private boolean endSession() {
        SessionController current = controller;
        if (current != null) {
            current.post(new SessionController.StopRequest());
            return true;
        }

        Runnable abort = sessionAbort;
        if (abort != null) {
            abort.run();
            return true;
        }
        return false;
    }

    @Override
    public void close() {
        closed = true;
        updateState(previous -> ProxyState.OFF);
        endSession();

        synchronized (pairingLock) {
            if (pending != null) {
                closeQuietly(pending.socket());
                pending = null;
            }
        }
        ServerSocket server = socket;
        if (server != null) closeQuietly(server);
    }

    private void acceptLoop() {
        while (!closed) {
            try {
                Socket client = socket.accept();
                Thread.ofVirtual().name("dualclient-connection").start(() -> handle(client));
            } catch (IOException e) {
                // Nothing accepts connections after this, so the snapshot must stop claiming
                // the proxy is listening.
                if (!closed) SmoleAddon.LOG.warn("DualClient: accept failed", e);
                updateState(previous -> ProxyState.OFF);
                return;
            }
        }
    }

    private void handle(Socket client) {
        try {
            client.setTcpNoDelay(true);
            PushbackInputStream in = new PushbackInputStream(new BufferedInputStream(client.getInputStream()), 1);
            byte[] handshake = FrameCodec.readFrame(in);
            ClientIntentionPacket intention = Payloads.decode(ClientIntentionPacket.STREAM_CODEC,
                FrameCodec.decode(handshake, FrameCodec.NO_COMPRESSION).payload());

            switch (intention.intention()) {
                case STATUS -> forwardStatus(client, in, intention);
                case LOGIN -> beginLogin(client, in, intention);
                default -> {
                    disconnect(client, "DualClient не поддерживает этот тип подключения.");
                    closeQuietly(client);
                }
            }
        } catch (IOException | RuntimeException e) {
            // Payloads.decode runs the game's codecs over bytes off a socket, and anything on
            // the network can reach them: an HTTP GET arrives as a frame of length 0x47 whose
            // readUtf runs off the end. Those throw unchecked, and an unchecked exception out
            // of this virtual thread would leave the socket open. Same widening as
            // SessionController.handle.
            closeQuietly(client);
        }
    }

    private void beginLogin(Socket client, PushbackInputStream in, ClientIntentionPacket intention) throws IOException {
        // Fast feedback only: refuses an obvious third client before it even waits. This is
        // NOT the gate against a session already running -- beginLogin can block for an
        // unbounded time after this read (the hello read below, then up to
        // PARTNER_HANDOFF_TIMEOUT_MS at the watcher hand-off), so a read here can go stale
        // long before a decision is made. The real gate is the compare-and-set in
        // runSession; do not remove this check as "redundant" and do not treat it as
        // sufficient on its own -- both exist on purpose.
        if (sessionActive.get()) {
            disconnect(client, "DualClient: сессия уже идёт, дождитесь её завершения.");
            closeQuietly(client);
            return;
        }

        if (intention.protocolVersion() != SharedConstants.getProtocolVersion()) {
            disconnect(client, "Версия клиента не совпадает с версией DualClient (протокол "
                + SharedConstants.getProtocolVersion() + ").");
            closeQuietly(client);
            return;
        }

        byte[] helloFrame = FrameCodec.readFrame(in);
        String nickname = Payloads.decode(ServerboundHelloPacket.STREAM_CODEC,
            FrameCodec.decode(helloFrame, FrameCodec.NO_COMPRESSION).payload()).name();

        Pending mine = new Pending(client, in, helloFrame, nickname, new AtomicBoolean(),
            new CountDownLatch(1), new AtomicBoolean());
        Pending partner;
        synchronized (pairingLock) {
            partner = pending;
            if (partner == null) {
                pending = mine;
            } else {
                pending = null;
            }
        }

        if (partner == null) {
            updateState(previous -> previous.withSession(nickname, System.currentTimeMillis()));
            listener.onClientJoined(ClientId.PRIMARY);
            waitForPartner(mine);
            return;
        }

        partner.paired().set(true);
        mine.paired().set(true);

        // PushbackInputStream is not synchronized: the primary's watcher thread (below) may
        // still be inside a blocking read on partner.in() right up until it observes `paired`.
        // Nothing may touch that stream — including starting the session's own reader on it —
        // until the watcher has actually returned and handed it back, so wait for that instead
        // of trusting the flag alone.
        boolean settled;
        try {
            settled = partner.watcherDone().await(PARTNER_HANDOFF_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            settled = false;
        }

        if (!settled) {
            disconnect(mine.socket(), "DualClient: не удалось подключиться ко второму клиенту, попробуйте снова.");
            closeQuietly(mine.socket());
            closeQuietly(partner.socket());
            markBothOffline();
            return;
        }

        if (partner.dead().get()) {
            disconnect(mine.socket(), "DualClient: основной клиент отключился, не дождавшись второго.");
            closeQuietly(mine.socket());
            closeQuietly(partner.socket());
            return;
        }

        updateState(previous -> previous.withActive(ClientId.PRIMARY));
        listener.onClientJoined(ClientId.SECONDARY);
        runSession(partner, mine);
    }

    /**
     * Watches the waiting primary until its partner arrives. A healthy client says nothing
     * between its hello and the server's answer, but a byte arriving early is not treated as
     * a dead pairing: it is pushed back onto the stream for the session's own reader to take,
     * and the wait goes on. Only end of stream or an IO failure — an actual hang-up — marks
     * this primary dead.
     *
     * <p>{@code watcherDone} counts down in {@code finally} on every exit path, so a pairing
     * secondary can wait for this thread to be genuinely finished with {@code mine.in()}
     * before any other thread touches it. {@code dead} is set from a hang-up witnessed
     * directly in this loop ({@code primaryGone}), not by re-reading {@code paired} — a
     * secondary can win the pairing lock in the gap between this thread's {@code read()}
     * returning and its own cleanup below, which would otherwise make a dead primary look
     * successfully paired.
     */
    private void waitForPartner(Pending mine) {
        boolean primaryGone = false;
        try {
            try {
                mine.socket().setSoTimeout(PENDING_POLL_MS);
                while (!mine.paired().get() && !closed) {
                    try {
                        int read = mine.in().read();
                        if (read < 0) {
                            primaryGone = true;
                            break;
                        }
                        mine.in().unread(read);
                        Thread.sleep(PENDING_POLL_MS);
                    } catch (SocketTimeoutException expected) {
                        // a silent client is a healthy one
                    }
                }
            } catch (IOException e) {
                primaryGone = true;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }

            if (!primaryGone && mine.paired().get()) return;

            mine.dead().set(true);
            synchronized (pairingLock) {
                if (pending == mine) pending = null;
            }
            listener.onClientLeft(ClientId.PRIMARY);
            closeQuietly(mine.socket());
        } finally {
            mine.watcherDone().countDown();
        }
    }

    private void runSession(Pending primary, Pending secondary) {
        // The point of no return: whichever pairing wins this CAS is the only one allowed
        // to start a session until the finally block below clears the flag again. A losing
        // pairing must not have set sessionActive itself (the early read in beginLogin is
        // only fast feedback), so it refuses both its own clients here instead of starting
        // a thread that would silently overwrite `controller` out from under a session that
        // is already running or still logging in.
        if (!sessionActive.compareAndSet(false, true)) {
            String busy = "DualClient: сессия уже идёт, дождитесь её завершения.";
            disconnect(primary.socket(), busy);
            disconnect(secondary.socket(), busy);
            closeQuietly(primary.socket());
            closeQuietly(secondary.socket());
            markBothOffline();
            return;
        }

        // Published before the thread starts, so a session that has reached this point can be
        // stopped. Two windows remain and are known: close() landing between the compare-and-set
        // above and this assignment sees neither a controller nor a hook, and close() landing
        // inside beginLogin's hand-off wait cannot reach that pairing at all, because it is no
        // longer in `pending`. Both end with a session relaying after the module was disabled.
        // A `if (closed) { markBothOffline(); refuse both; return; }` immediately after the CAS
        // closes the first; the second needs the pairing to stay reachable while it waits.
        AtomicBoolean aborted = new AtomicBoolean();
        sessionAbort = () -> {
            aborted.set(true);
            closeQuietly(primary.socket());
            closeQuietly(secondary.socket());
        };

        Thread.ofVirtual().name("dualclient-session").start(() -> {
            try {
                primary.socket().setSoTimeout(0);
                secondary.socket().setSoTimeout(0);

                SessionController session = ProxySession.connect(ids, settings.serverAddress(),
                    new ProxySession.Client(primary.socket(), primary.in(), primary.helloFrame(), primary.nickname()),
                    new ProxySession.Client(secondary.socket(), secondary.in(), secondary.helloFrame(),
                        secondary.nickname()),
                    listener, aborted);
                if (session == null) return;

                controller = session;
                session.run();
            } catch (IOException e) {
                // The two setSoTimeout calls are the only checked-throwing statements outside
                // ProxySession here, and they throw exactly when the primary died in the
                // hand-off window — leaving both client sockets open behind them.
                SmoleAddon.LOG.warn("DualClient: session failed to start", e);
                closeQuietly(primary.socket());
                closeQuietly(secondary.socket());
            } finally {
                // Snapshot first, flag last: a primary that pairs in the gap between the two
                // would otherwise have its "online" write overwritten by the reset below.
                controller = null;
                sessionAbort = null;
                updateState(previous -> closed ? ProxyState.OFF : ProxyState.listening(settings.serverAddress()));
                sessionActive.set(false);
            }
        });
    }

    /** Status pings are spliced straight through: only the handshake is rewritten. */
    private void forwardStatus(Socket client, InputStream in, ClientIntentionPacket intention) {
        Socket upstream = new Socket();
        try {
            ServerAddress parsed = ServerAddress.parseString(settings.serverAddress());
            InetSocketAddress remote = ServerNameResolver.DEFAULT.resolveAddress(parsed)
                .map(ResolvedServerAddress::asInetSocketAddress)
                .orElse(null);
            if (remote == null) {
                closeQuietly(client);
                return;
            }

            upstream.connect(remote, CONNECT_TIMEOUT_MS);
            OutputStream upstreamOut = upstream.getOutputStream();
            FrameCodec.writeFrame(upstreamOut, FrameCodec.encode(new PacketData(
                ids.id(ConnectionProtocol.HANDSHAKING, HandshakePacketTypes.CLIENT_INTENTION),
                Payloads.encode(ClientIntentionPacket.STREAM_CODEC, new ClientIntentionPacket(
                    intention.protocolVersion(), parsed.getHost(), parsed.getPort(), ClientIntent.STATUS))),
                FrameCodec.NO_COMPRESSION));

            Socket finalUpstream = upstream;
            Thread.ofVirtual().name("dualclient-status-up")
                .start(() -> pump(in, upstreamOut, client, finalUpstream));
            pump(upstream.getInputStream(), client.getOutputStream(), client, upstream);
        } catch (IOException e) {
            closeQuietly(client);
            closeQuietly(upstream);
        }
    }

    private static void pump(InputStream from, OutputStream to, Socket first, Socket second) {
        try {
            from.transferTo(to);
            to.flush();
        } catch (IOException ignored) {
            // either end hanging up ends the ping
        } finally {
            closeQuietly(first);
            closeQuietly(second);
        }
    }

    private void disconnect(Socket client, String message) {
        try {
            FrameCodec.writeFrame(client.getOutputStream(), FrameCodec.encode(new PacketData(
                ids.id(ConnectionProtocol.LOGIN, LoginPacketTypes.CLIENTBOUND_LOGIN_DISCONNECT),
                Payloads.encode(ClientboundLoginDisconnectPacket.STREAM_CODEC,
                    new ClientboundLoginDisconnectPacket(Component.literal(message)))), FrameCodec.NO_COMPRESSION));
        } catch (IOException ignored) {
            // a client that already left cannot be told why
        }
    }

    private static void closeQuietly(Closeable socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // closing a socket that is already gone is not news
        }
    }
}
