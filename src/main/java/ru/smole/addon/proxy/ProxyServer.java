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
import java.util.concurrent.atomic.AtomicBoolean;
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

    private final Settings settings;
    private final SessionListener listener;
    private final ProtocolIds ids;
    private final Object pairingLock = new Object();

    private volatile ServerSocket socket;
    private volatile boolean closed;
    private volatile SessionController controller;
    private volatile ProxyState state = ProxyState.OFF;
    private Pending pending;

    private record Pending(Socket socket, PushbackInputStream in, byte[] helloFrame, String nickname,
        AtomicBoolean paired) {
    }

    public ProxyServer(Settings settings, SessionListener listener) {
        this.settings = settings;
        this.listener = listener;
        this.ids = ProtocolIds.ofRunningVersion();
    }

    public void start() throws IOException {
        ServerSocket server = new ServerSocket();
        server.setReuseAddress(true);
        server.bind(new InetSocketAddress(settings.bindAddress(), settings.bindPort()));
        socket = server;
        state = ProxyState.listening(settings.serverAddress());

        Thread.ofVirtual().name("dualclient-accept").start(this::acceptLoop);
    }

    public void requestSwap() {
        SessionController current = controller;
        if (current != null) current.post(new SessionController.SwapRequest());
    }

    public ProxyState state() {
        return state;
    }

    @Override
    public void close() {
        closed = true;
        state = ProxyState.OFF;

        SessionController current = controller;
        if (current != null) current.post(new SessionController.StopRequest());

        synchronized (pairingLock) {
            if (pending != null) {
                closeQuietly(pending.socket());
                pending = null;
            }
        }
        ServerSocket server = socket;
        if (server != null) {
            try {
                server.close();
            } catch (IOException ignored) {
                // closing a listener that is already gone is not news
            }
        }
    }

    private void acceptLoop() {
        while (!closed) {
            try {
                Socket client = socket.accept();
                Thread.ofVirtual().name("dualclient-connection").start(() -> handle(client));
            } catch (IOException e) {
                if (!closed) SmoleAddon.LOG.warn("DualClient: accept failed", e);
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
        } catch (IOException e) {
            closeQuietly(client);
        }
    }

    private void beginLogin(Socket client, PushbackInputStream in, ClientIntentionPacket intention) throws IOException {
        if (intention.protocolVersion() != SharedConstants.getProtocolVersion()) {
            disconnect(client, "Версия клиента не совпадает с версией DualClient (протокол "
                + SharedConstants.getProtocolVersion() + ").");
            closeQuietly(client);
            return;
        }

        byte[] helloFrame = FrameCodec.readFrame(in);
        String nickname = Payloads.decode(ServerboundHelloPacket.STREAM_CODEC,
            FrameCodec.decode(helloFrame, FrameCodec.NO_COMPRESSION).payload()).name();

        Pending mine = new Pending(client, in, helloFrame, nickname, new AtomicBoolean());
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
            state = state.withClient(ClientId.PRIMARY, true).withSession(nickname, System.currentTimeMillis());
            listener.onClientJoined(ClientId.PRIMARY);
            waitForPartner(mine);
            return;
        }

        partner.paired().set(true);
        mine.paired().set(true);
        state = state.withClient(ClientId.SECONDARY, true).withActive(ClientId.PRIMARY);
        listener.onClientJoined(ClientId.SECONDARY);
        runSession(partner, mine);
    }

    /**
     * Watches the waiting primary until its partner arrives. A healthy client says nothing
     * between its hello and the server's answer, so anything readable here is either a
     * hang-up or a client that is not going to behave; a byte that does arrive is pushed
     * back so the session still sees it.
     */
    private void waitForPartner(Pending mine) {
        try {
            mine.socket().setSoTimeout(PENDING_POLL_MS);
            while (!mine.paired().get() && !closed) {
                try {
                    int read = mine.in().read();
                    if (read < 0) break;
                    mine.in().unread(read);
                    Thread.sleep(PENDING_POLL_MS);
                } catch (SocketTimeoutException expected) {
                    // a silent client is a healthy one
                }
            }
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
        }

        if (mine.paired().get()) return;

        synchronized (pairingLock) {
            if (pending == mine) pending = null;
        }
        state = state.withClient(ClientId.PRIMARY, false);
        listener.onClientLeft(ClientId.PRIMARY);
        closeQuietly(mine.socket());
    }

    private void runSession(Pending primary, Pending secondary) {
        Thread.ofVirtual().name("dualclient-session").start(() -> {
            try {
                primary.socket().setSoTimeout(0);
                secondary.socket().setSoTimeout(0);

                SessionController session = ProxySession.connect(ids, settings.serverAddress(),
                    new ProxySession.Client(primary.socket(), primary.in(), primary.helloFrame(), primary.nickname()),
                    new ProxySession.Client(secondary.socket(), secondary.in(), secondary.helloFrame(),
                        secondary.nickname()),
                    listener);
                if (session == null) return;

                controller = session;
                session.run();
            } catch (IOException e) {
                SmoleAddon.LOG.warn("DualClient: session failed to start", e);
            } finally {
                controller = null;
                state = closed ? ProxyState.OFF : ProxyState.listening(settings.serverAddress());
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

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // closing a socket that is already gone is not news
        }
    }
}
