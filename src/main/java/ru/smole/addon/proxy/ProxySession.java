package ru.smole.addon.proxy;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PushbackInputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntFunction;
import net.minecraft.SharedConstants;
import net.minecraft.client.multiplayer.resolver.ResolvedServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerNameResolver;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.handshake.ClientIntent;
import net.minecraft.network.protocol.handshake.ClientIntentionPacket;
import net.minecraft.network.protocol.handshake.HandshakePacketTypes;
import net.minecraft.network.protocol.login.ClientboundLoginCompressionPacket;
import net.minecraft.network.protocol.login.ClientboundLoginDisconnectPacket;
import net.minecraft.network.protocol.login.LoginPacketTypes;
import ru.smole.addon.SmoleAddon;

/**
 * The part between "two clients are paired" and "the controller is running": open the
 * upstream socket, replay the primary's login, and carry the login sequence far enough
 * that both clients believe they logged in.
 */
final class ProxySession {

    private static final int CONNECT_TIMEOUT_MS = 10_000;
    /**
     * How long the server is given to answer each step of the login. Only the TCP connect was
     * bounded before, so a server that completed the handshake and then said nothing parked
     * this thread forever with the session flag still set — every later pairing refused with
     * "a session is already running" and three sockets open until the game restarted.
     */
    private static final int LOGIN_READ_TIMEOUT_MS = 15_000;

    record Client(Socket socket, PushbackInputStream in, byte[] helloFrame, String nickname) {
    }

    private ProxySession() {
    }

    /**
     * @param aborted set by the module when it is shutting a session down that has not reached
     *     its controller yet; the login loop checks it between frames and gives up quietly,
     *     because the clients are already being closed by whoever set it
     * @return a wired controller ready to run, or null when the session could not start —
     *     in which case both clients have already been disconnected with a reason
     */
    static SessionController connect(ProtocolIds nativeIds, String serverAddress, int protocolVersion,
        Client primary, Client secondary, SessionListener listener, AtomicBoolean aborted,
        IntFunction<Optional<ProtocolIds>> crossVersionIds) {

        // A pair ViaFabricPlus has translated speaks another version's packet numbers, and
        // ViaVersion is the one that knows them. When it cannot say — no ViaVersion, or a
        // version it does not carry — the session still relays; it just stops reading what it
        // relays, which is what `wire == null` means from here on.
        ProtocolIds wire = protocolVersion == SharedConstants.getProtocolVersion()
            ? nativeIds : crossVersionIds.apply(protocolVersion).orElse(null);
        // Login ids have not renumbered since 1.20.5, so a pair whose version went unanswered
        // still gets through the sequence below on this build's numbers.
        ProtocolIds ids = wire != null ? wire : nativeIds;

        ServerAddress parsed = ServerAddress.parseString(serverAddress);
        InetSocketAddress remote = ServerNameResolver.DEFAULT.resolveAddress(parsed)
            .map(ResolvedServerAddress::asInetSocketAddress)
            .orElse(null);
        if (remote == null) {
            refuse(ids, FrameCodec.NO_COMPRESSION, "DualClient: could not resolve the address " + serverAddress,
                primary, secondary);
            return null;
        }

        Socket upstream = new Socket();
        int threshold = FrameCodec.NO_COMPRESSION;
        try {
            upstream.setTcpNoDelay(true);
            upstream.connect(remote, CONNECT_TIMEOUT_MS);
            upstream.setSoTimeout(LOGIN_READ_TIMEOUT_MS);

            InputStream upstreamIn = new BufferedInputStream(upstream.getInputStream());
            OutputStream upstreamOut = new BufferedOutputStream(upstream.getOutputStream());

            ClientIntentionPacket intention = new ClientIntentionPacket(
                protocolVersion, parsed.getHost(), parsed.getPort(), ClientIntent.LOGIN);
            FrameCodec.writeFrame(upstreamOut, FrameCodec.encode(new PacketData(
                ids.id(ConnectionProtocol.HANDSHAKING, HandshakePacketTypes.CLIENT_INTENTION),
                Payloads.encode(ClientIntentionPacket.STREAM_CODEC, intention)), FrameCodec.NO_COMPRESSION));
            FrameCodec.writeFrame(upstreamOut, primary.helloFrame());

            while (true) {
                if (aborted.get()) {
                    closeQuietly(upstream, primary, secondary);
                    return null;
                }

                byte[] frame = FrameCodec.readFrame(upstreamIn);
                int id = FrameCodec.peekId(frame, threshold);

                if (id == ids.id(ConnectionProtocol.LOGIN, LoginPacketTypes.CLIENTBOUND_LOGIN_COMPRESSION)) {
                    // read while compression is still off, and it is the packet that turns it on
                    threshold = Payloads.decode(ClientboundLoginCompressionPacket.STREAM_CODEC,
                        FrameCodec.decode(frame, FrameCodec.NO_COMPRESSION).payload()).getCompressionThreshold();
                    writeToBoth(frame, primary, secondary);
                } else if (id == ids.id(ConnectionProtocol.LOGIN, LoginPacketTypes.CLIENTBOUND_LOGIN_FINISHED)) {
                    writeToBoth(frame, primary, secondary);
                    break;
                } else if (id == ids.id(ConnectionProtocol.LOGIN, LoginPacketTypes.CLIENTBOUND_LOGIN_DISCONNECT)) {
                    writeToBoth(frame, primary, secondary);
                    closeQuietly(upstream, primary, secondary);
                    return null;
                } else if (id == ids.id(ConnectionProtocol.LOGIN, LoginPacketTypes.CLIENTBOUND_HELLO)) {
                    refuse(ids, threshold,
                        "The server is in online mode. DualClient only works with offline-mode servers.",
                        primary, secondary);
                    closeQuietly(upstream);
                    return null;
                } else {
                    refuse(ids, threshold,
                        "The server sent login packet " + id + ", which DualClient does not support.",
                        primary, secondary);
                    closeQuietly(upstream);
                    return null;
                }
            }

            // Everything past the login — the phase machines, the ping and keep-alive
            // bookkeeping, the mirrored position — is keyed on ids. On a translated stream this
            // build's numbers belong to other packets, so without an answer from ViaVersion the
            // session relays and looks at nothing.
            if (protocolVersion != SharedConstants.getProtocolVersion()) {
                SmoleAddon.LOG.info("DualClient: the pair speaks protocol {}, this client {} — {}",
                    protocolVersion, SharedConstants.getProtocolVersion(),
                    wire != null ? "ids taken from ViaVersion" : "relaying without the sync packets");
            }
            SessionProtocol protocol = wire != null ? new SessionProtocol(wire) : SessionProtocol.opaque();
            protocol.setThreshold(threshold);

            // The bound above covers the login only. A play connection is legitimately silent
            // for long stretches, so it goes away before the links take the socket over.
            upstream.setSoTimeout(0);

            BlockingQueue<SessionController.Event> events = new LinkedBlockingQueue<>();
            FrameLink primaryLink = FrameLink.start(primary.socket(), primary.in(), "dualclient-primary",
                body -> events.add(new SessionController.ClientFrame(ClientId.PRIMARY, body)),
                () -> events.add(new SessionController.ClientGone(ClientId.PRIMARY)));
            FrameLink secondaryLink = FrameLink.start(secondary.socket(), secondary.in(), "dualclient-secondary",
                body -> events.add(new SessionController.ClientFrame(ClientId.SECONDARY, body)),
                () -> events.add(new SessionController.ClientGone(ClientId.SECONDARY)));
            FrameLink serverLink = FrameLink.start(upstream, upstreamIn, "dualclient-server",
                body -> events.add(new SessionController.ServerFrame(body)),
                () -> events.add(new SessionController.ServerGone()));

            Map<ClientId, FrameSink> sinks = new EnumMap<>(ClientId.class);
            sinks.put(ClientId.PRIMARY, primaryLink);
            sinks.put(ClientId.SECONDARY, secondaryLink);
            return new SessionController(protocol, sinks, serverLink, listener, events);
        } catch (SocketTimeoutException e) {
            SmoleAddon.LOG.warn("DualClient: the server accepted the connection and never finished the login", e);
            refuse(ids, threshold, "DualClient: the server " + serverAddress + " did not answer the login within "
                + (LOGIN_READ_TIMEOUT_MS / 1000) + "s.", primary, secondary);
            closeQuietly(upstream);
            return null;
        } catch (IOException e) {
            SmoleAddon.LOG.warn("DualClient: login sequence failed", e);
            refuse(ids, threshold, "DualClient: could not log in to " + serverAddress + " (" + e.getMessage() + ")",
                primary, secondary);
            closeQuietly(upstream);
            return null;
        }
    }

    private static void writeToBoth(byte[] frame, Client... clients) throws IOException {
        for (Client client : clients) {
            OutputStream out = client.socket().getOutputStream();
            FrameCodec.writeFrame(out, frame);
        }
    }

    private static void refuse(ProtocolIds ids, int threshold, String message, Client... clients) {
        SmoleAddon.LOG.info("DualClient: refusing the pair — {}", message);
        byte[] frame = FrameCodec.encode(new PacketData(
            ids.id(ConnectionProtocol.LOGIN, LoginPacketTypes.CLIENTBOUND_LOGIN_DISCONNECT),
            Payloads.encode(ClientboundLoginDisconnectPacket.STREAM_CODEC,
                new ClientboundLoginDisconnectPacket(Component.literal(message)))), threshold);

        for (Client client : clients) {
            try {
                FrameCodec.writeFrame(client.socket().getOutputStream(), frame);
            } catch (IOException ignored) {
                // the client that already left cannot be told why
            }
        }
        closeQuietly(clients);
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // closing a socket that is already gone is not news
        }
    }

    private static void closeQuietly(Client... clients) {
        for (Client client : clients) closeQuietly(client.socket());
    }

    private static void closeQuietly(Socket socket, Client... clients) {
        closeQuietly(socket);
        closeQuietly(clients);
    }
}
