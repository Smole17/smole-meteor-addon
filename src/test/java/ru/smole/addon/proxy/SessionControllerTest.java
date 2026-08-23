package ru.smole.addon.proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ru.smole.addon.proxy.ProtocolFixtures.GAME_CHAT;
import static ru.smole.addon.proxy.ProtocolFixtures.GAME_KEEP_ALIVE_C;
import static ru.smole.addon.proxy.ProtocolFixtures.GAME_KEEP_ALIVE_S;
import static ru.smole.addon.proxy.ProtocolFixtures.GAME_MOVE_POS_ROT;
import static ru.smole.addon.proxy.ProtocolFixtures.GAME_POSITION;
import static ru.smole.addon.proxy.ProtocolFixtures.frame;
import static ru.smole.addon.proxy.ProtocolFixtures.inGame;
import static ru.smole.addon.proxy.ProtocolFixtures.moveFrame;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Every case runs at both compression thresholds: off, and vanilla's default of 256, which is
 * what a real server sets and what the relayed frames, the synthesised ones and every
 * {@code peekId} inside the protocol therefore actually look like.
 */
class SessionControllerTest {

    private static final class Recorder implements FrameSink {
        final List<byte[]> frames = new ArrayList<>();
        final int threshold;
        boolean closed;

        Recorder(int threshold) {
            this.threshold = threshold;
        }

        @Override
        public void send(byte[] frameBody) {
            frames.add(frameBody);
        }

        @Override
        public void close() {
            closed = true;
        }

        int idOf(int index) throws IOException {
            return FrameCodec.decode(frames.get(index), threshold).id();
        }
    }

    private static final class Events implements SessionListener {
        final List<String> log = new ArrayList<>();

        @Override
        public void onControlChanged(ClientId active) {
            log.add("control:" + active);
        }

        @Override
        public void onClientLeft(ClientId client) {
            log.add("left:" + client);
        }

        @Override
        public void onSessionEnded(String reason) {
            log.add("ended:" + reason);
        }
    }

    private record Rig(SessionController controller, Recorder primary, Recorder secondary, Recorder server, Events events) {
    }

    private static Rig rig(int threshold) throws IOException {
        Recorder primary = new Recorder(threshold);
        Recorder secondary = new Recorder(threshold);
        Recorder server = new Recorder(threshold);
        Events events = new Events();
        Map<ClientId, FrameSink> clients = new EnumMap<>(ClientId.class);
        clients.put(ClientId.PRIMARY, primary);
        clients.put(ClientId.SECONDARY, secondary);
        return new Rig(new SessionController(inGame(threshold), clients, server, events),
            primary, secondary, server, events);
    }

    /** Posts the events, then a stop, and drains them all on this thread. */
    private static void drain(SessionController controller, SessionController.Event... events) {
        for (SessionController.Event event : events) controller.post(event);
        controller.post(new SessionController.StopRequest());
        controller.run();
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void only_the_active_client_reaches_the_server(int threshold) throws IOException {
        Rig rig = rig(threshold);

        drain(rig.controller(),
            new SessionController.ClientFrame(ClientId.SECONDARY, frame(threshold, GAME_CHAT, new byte[] {1})),
            new SessionController.ClientFrame(ClientId.PRIMARY, frame(threshold, GAME_CHAT, new byte[] {2})));

        assertEquals(1, rig.server().frames.size());
        assertEquals(GAME_CHAT, rig.server().idOf(0));
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void server_frames_reach_both_clients(int threshold) throws IOException {
        Rig rig = rig(threshold);

        drain(rig.controller(), new SessionController.ServerFrame(frame(threshold, GAME_CHAT, new byte[] {9})));

        assertEquals(1, rig.primary().frames.size());
        assertEquals(1, rig.secondary().frames.size());
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void the_active_client_s_movement_is_mirrored_to_the_other_one(int threshold) throws IOException {
        Rig rig = rig(threshold);

        drain(rig.controller(),
            new SessionController.ClientFrame(ClientId.PRIMARY, moveFrame(threshold, 1.0, 2.0, 3.0, 0f, 0f)));

        assertEquals(GAME_POSITION, rig.secondary().idOf(0));
        assertEquals(GAME_MOVE_POS_ROT, rig.server().idOf(0));
        assertTrue(rig.primary().frames.isEmpty());
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void a_departed_client_stops_receiving_and_is_closed(int threshold) throws IOException {
        Rig rig = rig(threshold);

        drain(rig.controller(),
            new SessionController.ClientGone(ClientId.SECONDARY),
            new SessionController.ServerFrame(frame(threshold, GAME_CHAT, new byte[] {1})));

        assertTrue(rig.secondary().closed);
        assertTrue(rig.secondary().frames.isEmpty());
        assertEquals(1, rig.primary().frames.size());
        assertTrue(rig.events().log.contains("left:SECONDARY"));
    }

    /**
     * {@code ClientFrame(P) … ClientGone(P)} is the ordinary ordering a {@link FrameLink}
     * reader produces on every disconnect: the last frames are already queued when the read
     * fails, so a frame from a client the controller has already buried is the normal case,
     * not a broken one.
     */
    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void a_frame_from_a_client_that_already_left_is_ignored(int threshold) throws IOException {
        Rig rig = rig(threshold);

        drain(rig.controller(),
            new SessionController.ClientGone(ClientId.PRIMARY),
            new SessionController.ClientFrame(ClientId.PRIMARY, frame(threshold, GAME_CHAT, new byte[] {1})),
            new SessionController.ClientFrame(ClientId.PRIMARY, moveFrame(threshold, 5.0, 6.0, 7.0, 0f, 0f)));

        assertTrue(rig.server().frames.isEmpty(), "a buried client cannot drive the account");
        assertTrue(rig.secondary().frames.isEmpty(), "and mirrors nothing to the survivor");
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void is_live_follows_each_client_s_departure(int threshold) throws IOException {
        Rig rig = rig(threshold);

        assertTrue(rig.controller().isLive(ClientId.PRIMARY));
        assertTrue(rig.controller().isLive(ClientId.SECONDARY));

        drain(rig.controller(), new SessionController.ClientGone(ClientId.SECONDARY));

        assertTrue(rig.controller().isLive(ClientId.PRIMARY));
        assertFalse(rig.controller().isLive(ClientId.SECONDARY));
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void losing_the_active_client_hands_control_over_and_flushes_its_answers(int threshold) throws IOException {
        Rig rig = rig(threshold);
        byte[] keepAlive = frame(threshold, GAME_KEEP_ALIVE_C,
            Payloads.encode(ClientboundKeepAlivePacket.STREAM_CODEC, new ClientboundKeepAlivePacket(4242L)));
        byte[] answer = frame(threshold, GAME_KEEP_ALIVE_S,
            Payloads.encode(ServerboundKeepAlivePacket.STREAM_CODEC, new ServerboundKeepAlivePacket(4242L)));

        drain(rig.controller(),
            new SessionController.ServerFrame(keepAlive),
            new SessionController.ClientFrame(ClientId.SECONDARY, answer),
            new SessionController.ClientGone(ClientId.PRIMARY));

        assertEquals(ClientId.SECONDARY, rig.controller().active());
        assertEquals(GAME_KEEP_ALIVE_S, rig.server().idOf(0), "the survivor's held-back answer is sent on");
        assertTrue(rig.events().log.contains("control:SECONDARY"));
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void losing_both_clients_ends_the_session(int threshold) throws IOException {
        Rig rig = rig(threshold);

        rig.controller().post(new SessionController.ClientGone(ClientId.PRIMARY));
        rig.controller().post(new SessionController.ClientGone(ClientId.SECONDARY));
        rig.controller().run();

        assertTrue(rig.server().closed);
        assertTrue(rig.events().log.stream().anyMatch(entry -> entry.startsWith("ended:")));
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void a_swap_moves_control_while_both_clients_are_live(int threshold) throws IOException {
        Rig rig = rig(threshold);

        drain(rig.controller(), new SessionController.SwapRequest());

        assertEquals(ClientId.SECONDARY, rig.controller().active());
        assertTrue(rig.events().log.contains("control:SECONDARY"));
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void a_swap_with_one_client_left_changes_nothing(int threshold) throws IOException {
        Rig rig = rig(threshold);

        drain(rig.controller(),
            new SessionController.ClientGone(ClientId.SECONDARY),
            new SessionController.SwapRequest());

        assertEquals(ClientId.PRIMARY, rig.controller().active());
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void the_server_going_away_ends_the_session(int threshold) throws IOException {
        Rig rig = rig(threshold);

        rig.controller().post(new SessionController.ServerGone());
        rig.controller().run();

        assertTrue(rig.primary().closed);
        assertTrue(rig.secondary().closed);
        assertTrue(rig.server().closed);
        assertTrue(rig.events().log.stream().anyMatch(entry -> entry.startsWith("ended:")));
    }

    /**
     * A move frame with valid framing but a truncated payload makes the game's own codec
     * throw unchecked, not {@link IOException}: this proves that failure still ends the
     * session gracefully instead of escaping {@code run()}. No {@code StopRequest} is
     * posted — the malformed frame itself must be what ends the session.
     */
    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void a_malformed_move_frame_from_the_active_client_ends_the_session_gracefully(int threshold) throws IOException {
        Rig rig = rig(threshold);

        rig.controller().post(new SessionController.ClientFrame(ClientId.PRIMARY,
            frame(threshold, GAME_MOVE_POS_ROT, new byte[0])));
        rig.controller().run();

        assertTrue(rig.primary().closed);
        assertTrue(rig.secondary().closed);
        assertTrue(rig.server().closed);
        assertTrue(rig.events().log.stream().anyMatch(entry -> entry.startsWith("ended:")));
    }
}
