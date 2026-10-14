package ru.smole.addon.proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ru.smole.addon.proxy.ProtocolFixtures.CFG_KEEP_ALIVE_C;
import static ru.smole.addon.proxy.ProtocolFixtures.CFG_KEEP_ALIVE_S;
import static ru.smole.addon.proxy.ProtocolFixtures.CFG_PING;
import static ru.smole.addon.proxy.ProtocolFixtures.CFG_PONG;
import static ru.smole.addon.proxy.ProtocolFixtures.GAME_ACCEPT_TELEPORT;
import static ru.smole.addon.proxy.ProtocolFixtures.GAME_CONFIG_ACK;
import static ru.smole.addon.proxy.ProtocolFixtures.GAME_CONTAINER_CLOSE_C;
import static ru.smole.addon.proxy.ProtocolFixtures.GAME_CONTAINER_CLOSE_S;
import static ru.smole.addon.proxy.ProtocolFixtures.GAME_KEEP_ALIVE_C;
import static ru.smole.addon.proxy.ProtocolFixtures.GAME_KEEP_ALIVE_S;
import static ru.smole.addon.proxy.ProtocolFixtures.GAME_MOVE_POS_ROT;
import static ru.smole.addon.proxy.ProtocolFixtures.GAME_OPEN_SCREEN;
import static ru.smole.addon.proxy.ProtocolFixtures.GAME_PING;
import static ru.smole.addon.proxy.ProtocolFixtures.GAME_PLAYER_INPUT;
import static ru.smole.addon.proxy.ProtocolFixtures.GAME_PONG;
import static ru.smole.addon.proxy.ProtocolFixtures.GAME_POSITION;
import static ru.smole.addon.proxy.ProtocolFixtures.GAME_SET_CARRIED;
import static ru.smole.addon.proxy.ProtocolFixtures.GAME_START_CONFIGURATION;
import static ru.smole.addon.proxy.ProtocolFixtures.LOGIN_ACK;
import static ru.smole.addon.proxy.ProtocolFixtures.empty;
import static ru.smole.addon.proxy.ProtocolFixtures.frame;
import static ru.smole.addon.proxy.ProtocolFixtures.inGame;
import static ru.smole.addon.proxy.ProtocolFixtures.inLogin;
import static ru.smole.addon.proxy.ProtocolFixtures.moveFrame;

import java.io.IOException;
import java.util.List;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.world.entity.player.Input;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.smole.addon.proxy.SessionProtocol.Decision;
import ru.smole.addon.proxy.SessionProtocol.Destination;
import ru.smole.addon.proxy.SessionProtocol.Outbound;
import ru.smole.addon.proxy.SessionProtocol.Phase;

/**
 * Ids come from {@link ProtocolFixtures} and are arbitrary; the point is that nothing in
 * {@link SessionProtocol} hardcodes them.
 *
 * <p>Every case runs at both compression thresholds. Compression off is the shape the tests
 * were written against; 256 is vanilla's default, which means it is the shape every real
 * server actually produces — and it takes a different branch in {@code peekId}, in
 * {@code decode} and in {@code encode}.
 */
class SessionProtocolTest {

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void phases_advance_for_each_client_separately(int threshold) throws IOException {
        SessionProtocol protocol = inLogin(threshold);

        protocol.onClientFrame(ClientId.PRIMARY, frame(threshold, LOGIN_ACK, empty()), true, true);

        assertEquals(Phase.CONFIGURATION, protocol.phaseOut(ClientId.PRIMARY));
        assertEquals(Phase.LOGIN, protocol.phaseOut(ClientId.SECONDARY));
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void a_server_start_configuration_pulls_both_clients_back(int threshold) throws IOException {
        SessionProtocol protocol = inGame(threshold);

        protocol.onServerFrame(frame(threshold, GAME_START_CONFIGURATION, empty()), ClientId.PRIMARY, true);

        assertEquals(Phase.CONFIGURATION, protocol.phaseIn(ClientId.PRIMARY));
        assertEquals(Phase.CONFIGURATION, protocol.phaseIn(ClientId.SECONDARY));
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void movement_by_the_active_client_mirrors_a_position_to_the_other_one(int threshold) throws IOException {
        SessionProtocol protocol = inGame(threshold);

        Decision decision = protocol.onClientFrame(ClientId.PRIMARY,
            moveFrame(threshold, 10.5, 64.0, -3.25, 90f, 12f), true, true);

        assertTrue(decision.relayToServer());
        assertEquals(1, decision.extras().size());
        Outbound mirror = decision.extras().get(0);
        assertEquals(Destination.SECONDARY, mirror.destination());
        assertEquals(GAME_POSITION, mirror.packet().id());

        ClientboundPlayerPositionPacket position =
            Payloads.decode(ClientboundPlayerPositionPacket.STREAM_CODEC, mirror.packet().payload());
        assertEquals(SessionProtocol.SYNTHETIC_TELEPORT_ID, position.id());
        assertEquals(10.5, position.change().position().x());
        assertEquals(-3.25, position.change().position().z());
        assertEquals(90f, position.change().yRot());
    }

    /**
     * A pair whose protocol this client does not itself speak — ViaFabricPlus translating both
     * clients down to the version the server runs — is relayed frame for frame. Every id this
     * class reads is the running version's, so reading them at all would be reading someone
     * else's numbers into someone else's packets.
     */
    @Test
    void an_opaque_protocol_relays_what_an_inspecting_one_acts_on() throws IOException {
        int threshold = FrameCodec.NO_COMPRESSION;
        byte[] move = moveFrame(threshold, 10.5, 64.0, -3.25, 90f, 12f);
        assertFalse(inGame(threshold).onClientFrame(ClientId.PRIMARY, move, true, true).extras().isEmpty(),
            "the fixture stopped mirroring movement, so this test would prove nothing");

        SessionProtocol opaque = SessionProtocol.opaque();
        opaque.setThreshold(threshold);

        Decision decision = opaque.onClientFrame(ClientId.PRIMARY, move, true, true);
        assertTrue(decision.relayToServer());
        assertTrue(decision.extras().isEmpty(), "an opaque protocol synthesised a packet");
        assertTrue(opaque.onServerFrame(frame(threshold, GAME_KEEP_ALIVE_C,
            Payloads.encode(ClientboundKeepAlivePacket.STREAM_CODEC, new ClientboundKeepAlivePacket(12345L))),
            ClientId.PRIMARY, true).isEmpty());
        assertTrue(opaque.onControlChange(ClientId.SECONDARY).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void the_inactive_client_s_movement_mirrors_nothing(int threshold) throws IOException {
        SessionProtocol protocol = inGame(threshold);

        Decision decision = protocol.onClientFrame(ClientId.SECONDARY, moveFrame(threshold, 1, 2, 3, 0f, 0f),
            false, true);

        assertTrue(decision.extras().isEmpty());
        // relayToServer() stays true here — dropping an inactive client's frame is the
        // controller's job (task 5), not this class's; see Decision's javadoc.
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void an_ack_for_our_own_teleport_never_reaches_the_server(int threshold) throws IOException {
        SessionProtocol protocol = inGame(threshold);
        byte[] ack = frame(threshold, GAME_ACCEPT_TELEPORT,
            Payloads.encode(ServerboundAcceptTeleportationPacket.STREAM_CODEC,
                new ServerboundAcceptTeleportationPacket(SessionProtocol.SYNTHETIC_TELEPORT_ID, 0, 0, 0, 0, 0)));

        assertFalse(protocol.onClientFrame(ClientId.PRIMARY, ack, true, true).relayToServer());
        assertFalse(protocol.onClientFrame(ClientId.PRIMARY, ack, true, false).relayToServer(),
            "still dropped once only one client is left");
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void an_ack_for_a_real_teleport_is_relayed(int threshold) throws IOException {
        SessionProtocol protocol = inGame(threshold);
        byte[] ack = frame(threshold, GAME_ACCEPT_TELEPORT,
            Payloads.encode(ServerboundAcceptTeleportationPacket.STREAM_CODEC,
                new ServerboundAcceptTeleportationPacket(4, 0, 0, 0, 0, 0)));

        assertTrue(protocol.onClientFrame(ClientId.PRIMARY, ack, true, true).relayToServer());
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void one_pong_reaches_the_server_per_ping(int threshold) throws IOException {
        SessionProtocol protocol = inGame(threshold);
        protocol.onServerFrame(frame(threshold, GAME_PING,
            Payloads.encode(ClientboundPingPacket.STREAM_CODEC, new ClientboundPingPacket(77))),
            ClientId.PRIMARY, true);

        byte[] pong = frame(threshold, GAME_PONG,
            Payloads.encode(ServerboundPongPacket.STREAM_CODEC, new ServerboundPongPacket(77)));

        assertFalse(protocol.onClientFrame(ClientId.SECONDARY, pong, false, true).relayToServer());
        assertTrue(protocol.onClientFrame(ClientId.PRIMARY, pong, true, true).relayToServer());
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void handover_answers_the_keep_alive_the_new_active_client_already_answered(int threshold) throws IOException {
        SessionProtocol protocol = inGame(threshold);
        protocol.onServerFrame(frame(threshold, GAME_KEEP_ALIVE_C,
            Payloads.encode(ClientboundKeepAlivePacket.STREAM_CODEC, new ClientboundKeepAlivePacket(12345L))),
            ClientId.PRIMARY, true);
        protocol.onClientFrame(ClientId.SECONDARY, frame(threshold, GAME_KEEP_ALIVE_S,
            Payloads.encode(ServerboundKeepAlivePacket.STREAM_CODEC, new ServerboundKeepAlivePacket(12345L))),
            false, true);

        List<Outbound> resync = protocol.onControlChange(ClientId.SECONDARY);

        Outbound answer = resync.get(0);
        assertEquals(Destination.SERVER, answer.destination());
        assertEquals(GAME_KEEP_ALIVE_S, answer.packet().id());
        assertEquals(12345L, Payloads.decode(ServerboundKeepAlivePacket.STREAM_CODEC, answer.packet().payload()).getId());
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void closing_a_container_is_echoed_to_the_other_client(int threshold) throws IOException {
        SessionProtocol protocol = inGame(threshold);
        byte[] close = frame(threshold, GAME_CONTAINER_CLOSE_S,
            Payloads.encode(ServerboundContainerClosePacket.STREAM_CODEC, new ServerboundContainerClosePacket(4)));

        Decision decision = protocol.onClientFrame(ClientId.PRIMARY, close, true, true);

        assertTrue(decision.relayToServer());
        assertEquals(1, decision.extras().size());
        assertEquals(Destination.SECONDARY, decision.extras().get(0).destination());
        assertEquals(GAME_CONTAINER_CLOSE_C, decision.extras().get(0).packet().id());
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void handover_closes_a_container_the_server_still_believes_is_open(int threshold) throws IOException {
        SessionProtocol protocol = inGame(threshold);
        // ClientboundOpenScreenPacket's payload begins with the container id as a varint
        protocol.onServerFrame(frame(threshold, GAME_OPEN_SCREEN, new byte[] {9, 1, 0, 0}), ClientId.PRIMARY, true);

        List<Outbound> resync = protocol.onControlChange(ClientId.SECONDARY);

        assertTrue(resync.stream().anyMatch(o -> o.destination() == Destination.SERVER
            && o.packet().id() == GAME_CONTAINER_CLOSE_S));
        assertEquals(2, resync.stream().filter(o -> o.packet().id() == GAME_CONTAINER_CLOSE_C).count(),
            "both clients are told to close it");
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void handover_restores_the_new_active_client_s_slot_and_input(int threshold) throws IOException {
        SessionProtocol protocol = inGame(threshold);
        protocol.onClientFrame(ClientId.PRIMARY, frame(threshold, GAME_SET_CARRIED,
            Payloads.encode(ServerboundSetCarriedItemPacket.STREAM_CODEC, new ServerboundSetCarriedItemPacket(0))),
            true, true);
        protocol.onClientFrame(ClientId.SECONDARY, frame(threshold, GAME_SET_CARRIED,
            Payloads.encode(ServerboundSetCarriedItemPacket.STREAM_CODEC, new ServerboundSetCarriedItemPacket(7))),
            false, true);
        protocol.onClientFrame(ClientId.SECONDARY, frame(threshold, GAME_PLAYER_INPUT,
            Payloads.encode(ServerboundPlayerInputPacket.STREAM_CODEC,
                new ServerboundPlayerInputPacket(new Input(true, false, false, false, false, true, false)))),
            false, true);

        List<Outbound> resync = protocol.onControlChange(ClientId.SECONDARY);

        Outbound slot = resync.stream().filter(o -> o.packet().id() == GAME_SET_CARRIED).findFirst().orElseThrow();
        assertEquals(7, Payloads.decode(ServerboundSetCarriedItemPacket.STREAM_CODEC, slot.packet().payload()).getSlot());

        Outbound input = resync.stream().filter(o -> o.packet().id() == GAME_PLAYER_INPUT).findFirst().orElseThrow();
        assertTrue(Payloads.decode(ServerboundPlayerInputPacket.STREAM_CODEC, input.packet().payload()).input().shift());
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void handover_replays_the_new_active_client_s_last_movement(int threshold) throws IOException {
        SessionProtocol protocol = inGame(threshold);
        protocol.onClientFrame(ClientId.SECONDARY, moveFrame(threshold, 8.0, 70.0, 8.0, 45f, 0f), false, true);

        List<Outbound> resync = protocol.onControlChange(ClientId.SECONDARY);

        assertTrue(resync.stream().anyMatch(o -> o.destination() == Destination.SERVER
            && o.packet().id() == GAME_MOVE_POS_ROT));
    }

    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void a_handover_in_game_emits_the_whole_resync_set(int threshold) throws IOException {
        SessionProtocol protocol = withGameStateOnTheSecondary(threshold);

        List<Outbound> resync = protocol.onControlChange(ClientId.SECONDARY);

        assertEquals(List.of(GAME_PONG, GAME_CONTAINER_CLOSE_S, GAME_CONTAINER_CLOSE_C, GAME_CONTAINER_CLOSE_C,
            GAME_SET_CARRIED, GAME_PLAYER_INPUT, GAME_MOVE_POS_ROT),
            resync.stream().map(o -> o.packet().id()).toList());
    }

    /**
     * The same state, but the clients have followed the server into configuration first. Play
     * ids would be read there as whatever configuration packet carries that number; a slot, a
     * stance, a container and a position mean nothing in that phase anyway, so the answers the
     * server is still waiting for are all that is left to say.
     */
    @ParameterizedTest
    @ValueSource(ints = {FrameCodec.NO_COMPRESSION, ProtocolFixtures.VANILLA_THRESHOLD})
    void a_handover_in_configuration_flushes_answers_with_configuration_ids_and_nothing_else(int threshold)
        throws IOException {
        SessionProtocol protocol = withGameStateOnTheSecondary(threshold);
        protocol.onServerFrame(frame(threshold, GAME_START_CONFIGURATION, empty()), ClientId.PRIMARY, true);
        protocol.onClientFrame(ClientId.PRIMARY, frame(threshold, GAME_CONFIG_ACK, empty()), true, true);
        protocol.onClientFrame(ClientId.SECONDARY, frame(threshold, GAME_CONFIG_ACK, empty()), false, true);
        assertEquals(Phase.CONFIGURATION, protocol.phaseOut(ClientId.SECONDARY));

        protocol.onServerFrame(frame(threshold, CFG_KEEP_ALIVE_C,
            Payloads.encode(ClientboundKeepAlivePacket.STREAM_CODEC, new ClientboundKeepAlivePacket(31L))),
            ClientId.PRIMARY, true);
        protocol.onClientFrame(ClientId.SECONDARY, frame(threshold, CFG_KEEP_ALIVE_S,
            Payloads.encode(ServerboundKeepAlivePacket.STREAM_CODEC, new ServerboundKeepAlivePacket(31L))),
            false, true);
        protocol.onServerFrame(frame(threshold, CFG_PING,
            Payloads.encode(ClientboundPingPacket.STREAM_CODEC, new ClientboundPingPacket(12))),
            ClientId.PRIMARY, true);
        protocol.onClientFrame(ClientId.SECONDARY, frame(threshold, CFG_PONG,
            Payloads.encode(ServerboundPongPacket.STREAM_CODEC, new ServerboundPongPacket(12))), false, true);

        List<Outbound> resync = protocol.onControlChange(ClientId.SECONDARY);

        // The answer held from before the switch is still owed and still goes — under the
        // configuration id, because that is the protocol the connection is in now.
        assertEquals(List.of(CFG_PONG, CFG_KEEP_ALIVE_S, CFG_PONG),
            resync.stream().map(o -> o.packet().id()).toList());
        assertTrue(resync.stream().allMatch(o -> o.destination() == Destination.SERVER));
    }

    /**
     * Everything a handover to the secondary has to undo: an answer the server is still
     * waiting for, a container it believes is open, and a slot, stance and position it was
     * never told about because the primary was driving.
     */
    private static SessionProtocol withGameStateOnTheSecondary(int threshold) throws IOException {
        SessionProtocol protocol = inGame(threshold);
        protocol.onServerFrame(frame(threshold, GAME_PING,
            Payloads.encode(ClientboundPingPacket.STREAM_CODEC, new ClientboundPingPacket(3))),
            ClientId.PRIMARY, true);
        protocol.onClientFrame(ClientId.SECONDARY, frame(threshold, GAME_PONG,
            Payloads.encode(ServerboundPongPacket.STREAM_CODEC, new ServerboundPongPacket(3))), false, true);
        // ClientboundOpenScreenPacket's payload begins with the container id as a varint
        protocol.onServerFrame(frame(threshold, GAME_OPEN_SCREEN, new byte[] {9, 1, 0, 0}), ClientId.PRIMARY, true);
        protocol.onClientFrame(ClientId.SECONDARY, frame(threshold, GAME_SET_CARRIED,
            Payloads.encode(ServerboundSetCarriedItemPacket.STREAM_CODEC, new ServerboundSetCarriedItemPacket(7))),
            false, true);
        protocol.onClientFrame(ClientId.SECONDARY, frame(threshold, GAME_PLAYER_INPUT,
            Payloads.encode(ServerboundPlayerInputPacket.STREAM_CODEC,
                new ServerboundPlayerInputPacket(new Input(true, false, false, false, false, true, false)))),
            false, true);
        protocol.onClientFrame(ClientId.SECONDARY, moveFrame(threshold, 8.0, 70.0, 8.0, 45f, 0f), false, true);
        return protocol;
    }
}
