package ru.smole.addon.proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.BufferedInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.handshake.ClientIntent;
import net.minecraft.network.protocol.handshake.ClientIntentionPacket;
import net.minecraft.network.protocol.handshake.HandshakePacketTypes;
import net.minecraft.network.protocol.login.ClientboundLoginCompressionPacket;
import net.minecraft.network.protocol.login.LoginPacketTypes;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The waiting half of a pairing, over a real socket. Vanilla hangs a 30-second
 * {@code ReadTimeoutHandler} on every connection, so a primary left silent until its partner
 * shows up is killed by its own client — which is what the proxy has to keep from happening.
 *
 * <p>Reading the real ids means booting the game's registries, as in {@link ProtocolIdsTest};
 * the server under test has to speak the same numbers a real client would send.
 */
class ProxyServerTest {

    private static ProtocolIds ids;

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ids = ProtocolIds.ofRunningVersion();
    }

    @Test
    void a_primary_waiting_for_its_partner_is_kept_alive() throws Exception {
        int port = freePort();
        ProxyServer server = new ProxyServer(
            new ProxyServer.Settings("127.0.0.1", port, "example.invalid"), SessionListener.NONE, 100L);
        server.start();

        try (Socket client = new Socket(InetAddress.getLoopbackAddress(), port)) {
            client.setSoTimeout(5_000);
            login(client.getOutputStream(), port);

            // Three in a row: one could be a stray, a cadence cannot be.
            InputStream in = new BufferedInputStream(client.getInputStream());
            for (int i = 0; i < 3; i++) {
                PacketData packet = FrameCodec.decode(FrameCodec.readFrame(in), FrameCodec.NO_COMPRESSION);
                assertEquals(ids.id(ConnectionProtocol.LOGIN, LoginPacketTypes.CLIENTBOUND_LOGIN_COMPRESSION),
                    packet.id(), "keep-alive " + i + " was not a compression packet");
                assertEquals(FrameCodec.NO_COMPRESSION,
                    Payloads.decode(ClientboundLoginCompressionPacket.STREAM_CODEC, packet.payload())
                        .getCompressionThreshold(),
                    "the keep-alive turned compression on");
            }
        } finally {
            server.close();
        }
    }

    /**
     * ViaFabricPlus translates a client down to the version the server runs, so the pair's
     * protocol is the clients', not this build's. The handshake the proxy opens upstream has
     * to carry that number: a server that only speaks the older version would refuse the one
     * this client happens to be built against.
     */
    @Test
    void the_upstream_handshake_carries_the_protocol_the_clients_speak() throws Exception {
        int foreign = SharedConstants.getProtocolVersion() - 1;
        try (ServerSocket upstream = new ServerSocket(0, 2, InetAddress.getLoopbackAddress())) {
            int port = freePort();
            ProxyServer server = new ProxyServer(new ProxyServer.Settings("127.0.0.1", port,
                "127.0.0.1:" + upstream.getLocalPort()), SessionListener.NONE, 100L);
            server.start();

            try (Socket primary = join(port, foreign, "First");
                 Socket secondary = join(port, foreign, "Second");
                 Socket accepted = upstream.accept()) {

                accepted.setSoTimeout(5_000);
                PacketData handshake = FrameCodec.decode(
                    FrameCodec.readFrame(new BufferedInputStream(accepted.getInputStream())),
                    FrameCodec.NO_COMPRESSION);
                assertEquals(ids.id(ConnectionProtocol.HANDSHAKING, HandshakePacketTypes.CLIENT_INTENTION),
                    handshake.id());
                assertEquals(foreign, Payloads.decode(ClientIntentionPacket.STREAM_CODEC,
                    handshake.payload()).protocolVersion());
            } finally {
                server.close();
            }
        }
    }

    /** Two clients on different versions would speak past each other through one upstream link. */
    @Test
    void a_partner_on_another_protocol_is_refused() throws Exception {
        int port = freePort();
        ProxyServer server = new ProxyServer(new ProxyServer.Settings("127.0.0.1", port, "example.invalid"),
            SessionListener.NONE, 100_000L);
        server.start();

        try (Socket primary = join(port, SharedConstants.getProtocolVersion(), "First");
             Socket secondary = join(port, SharedConstants.getProtocolVersion() - 1, "Second")) {

            PacketData refusal = FrameCodec.decode(
                FrameCodec.readFrame(new BufferedInputStream(secondary.getInputStream())),
                FrameCodec.NO_COMPRESSION);
            assertEquals(ids.id(ConnectionProtocol.LOGIN, LoginPacketTypes.CLIENTBOUND_LOGIN_DISCONNECT),
                refusal.id(), "the mismatched client was not told why");
            assertEquals(-1, secondary.getInputStream().read(), "the mismatched client was left connected");

            // the primary is still the one waiting: a refused partner must not take it down
            assertEquals(0, primary.getInputStream().available());
        } finally {
            server.close();
        }
    }

    /** The handshake and hello a vanilla client sends before it goes quiet and waits. */
    private static void login(OutputStream out, int port) throws Exception {
        login(out, port, SharedConstants.getProtocolVersion(), "Tester");
    }

    private static void login(OutputStream out, int port, int protocol, String nickname) throws Exception {
        FrameCodec.writeFrame(out, FrameCodec.encode(new PacketData(
            ids.id(ConnectionProtocol.HANDSHAKING, HandshakePacketTypes.CLIENT_INTENTION),
            Payloads.encode(ClientIntentionPacket.STREAM_CODEC, new ClientIntentionPacket(
                protocol, "127.0.0.1", port, ClientIntent.LOGIN))),
            FrameCodec.NO_COMPRESSION));
        FrameCodec.writeFrame(out, FrameCodec.encode(new PacketData(
            ids.id(ConnectionProtocol.LOGIN, LoginPacketTypes.SERVERBOUND_HELLO),
            Payloads.encode(ServerboundHelloPacket.STREAM_CODEC,
                new ServerboundHelloPacket(nickname, UUID.nameUUIDFromBytes(nickname.getBytes())))),
            FrameCodec.NO_COMPRESSION));
    }

    private static Socket join(int port, int protocol, String nickname) throws Exception {
        Socket client = new Socket(InetAddress.getLoopbackAddress(), port);
        client.setSoTimeout(5_000);
        login(client.getOutputStream(), port, protocol, nickname);
        return client;
    }

    private static int freePort() throws Exception {
        try (ServerSocket probe = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return probe.getLocalPort();
        }
    }
}
