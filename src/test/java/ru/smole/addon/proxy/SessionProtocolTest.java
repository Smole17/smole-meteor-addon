package ru.smole.addon.proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.PacketType;
import net.minecraft.network.protocol.common.CommonPacketTypes;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.network.protocol.configuration.ConfigurationPacketTypes;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.GamePacketTypes;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.network.protocol.login.LoginPacketTypes;
import net.minecraft.world.entity.player.Input;
import org.junit.jupiter.api.Test;
import ru.smole.addon.proxy.SessionProtocol.Decision;
import ru.smole.addon.proxy.SessionProtocol.Destination;
import ru.smole.addon.proxy.SessionProtocol.Outbound;
import ru.smole.addon.proxy.SessionProtocol.Phase;

class SessionProtocolTest {

    // Ids are arbitrary here; the point is that nothing in SessionProtocol hardcodes them.
    private static final int LOGIN_ACK = 3;
    private static final int CFG_FINISH_S = 3;
    private static final int CFG_FINISH_C = 3;
    private static final int GAME_CONFIG_ACK = 15;
    private static final int GAME_ACCEPT_TELEPORT = 0;
    private static final int GAME_MOVE_POS_ROT = 30;
    private static final int GAME_POSITION = 65;
    private static final int GAME_PING = 54;
    private static final int GAME_PONG = 44;
    private static final int GAME_KEEP_ALIVE_C = 38;
    private static final int GAME_KEEP_ALIVE_S = 26;
    private static final int GAME_CONTAINER_CLOSE_C = 17;
    private static final int GAME_CONTAINER_CLOSE_S = 18;
    private static final int GAME_OPEN_SCREEN = 51;
    private static final int GAME_SET_CARRIED = 60;
    private static final int GAME_PLAYER_INPUT = 40;
    private static final int GAME_START_CONFIGURATION = 111;

    private static ProtocolIds ids() {
        Map<ConnectionProtocol, Map<PacketType<?>, Integer>> table = new HashMap<>();
        table.put(ConnectionProtocol.LOGIN, Map.of(
            LoginPacketTypes.SERVERBOUND_LOGIN_ACKNOWLEDGED, LOGIN_ACK));
        table.put(ConnectionProtocol.CONFIGURATION, Map.of(
            ConfigurationPacketTypes.SERVERBOUND_FINISH_CONFIGURATION, CFG_FINISH_S,
            ConfigurationPacketTypes.CLIENTBOUND_FINISH_CONFIGURATION, CFG_FINISH_C,
            CommonPacketTypes.CLIENTBOUND_PING, 5,
            CommonPacketTypes.SERVERBOUND_PONG, 6,
            CommonPacketTypes.CLIENTBOUND_KEEP_ALIVE, 7,
            CommonPacketTypes.SERVERBOUND_KEEP_ALIVE, 8));
        table.put(ConnectionProtocol.PLAY, Map.ofEntries(
            Map.entry(GamePacketTypes.SERVERBOUND_CONFIGURATION_ACKNOWLEDGED, GAME_CONFIG_ACK),
            Map.entry(GamePacketTypes.SERVERBOUND_ACCEPT_TELEPORTATION, GAME_ACCEPT_TELEPORT),
            Map.entry(GamePacketTypes.SERVERBOUND_MOVE_PLAYER_POS_ROT, GAME_MOVE_POS_ROT),
            Map.entry(GamePacketTypes.SERVERBOUND_MOVE_PLAYER_POS, 29),
            Map.entry(GamePacketTypes.SERVERBOUND_MOVE_PLAYER_ROT, 31),
            Map.entry(GamePacketTypes.CLIENTBOUND_PLAYER_POSITION, GAME_POSITION),
            Map.entry(GamePacketTypes.CLIENTBOUND_START_CONFIGURATION, GAME_START_CONFIGURATION),
            Map.entry(GamePacketTypes.CLIENTBOUND_CONTAINER_CLOSE, GAME_CONTAINER_CLOSE_C),
            Map.entry(GamePacketTypes.SERVERBOUND_CONTAINER_CLOSE, GAME_CONTAINER_CLOSE_S),
            Map.entry(GamePacketTypes.CLIENTBOUND_OPEN_SCREEN, GAME_OPEN_SCREEN),
            Map.entry(GamePacketTypes.SERVERBOUND_SET_CARRIED_ITEM, GAME_SET_CARRIED),
            Map.entry(GamePacketTypes.SERVERBOUND_PLAYER_INPUT, GAME_PLAYER_INPUT),
            Map.entry(CommonPacketTypes.CLIENTBOUND_PING, GAME_PING),
            Map.entry(CommonPacketTypes.SERVERBOUND_PONG, GAME_PONG),
            Map.entry(CommonPacketTypes.CLIENTBOUND_KEEP_ALIVE, GAME_KEEP_ALIVE_C),
            Map.entry(CommonPacketTypes.SERVERBOUND_KEEP_ALIVE, GAME_KEEP_ALIVE_S)));
        return new ProtocolIds(table);
    }

    private static byte[] frame(int id, byte[] payload) {
        return FrameCodec.encode(new PacketData(id, payload), FrameCodec.NO_COMPRESSION);
    }

    private static byte[] empty() {
        return new byte[0];
    }

    private static byte[] moveFrame(double x, double y, double z, float yaw, float pitch) {
        return frame(GAME_MOVE_POS_ROT, Payloads.encode(ServerboundMovePlayerPacket.PosRot.STREAM_CODEC,
            new ServerboundMovePlayerPacket.PosRot(x, y, z, yaw, pitch, true, false)));
    }

    /** Walks both clients from login into play, the way a real session does. */
    private static SessionProtocol inGame() throws IOException {
        SessionProtocol protocol = new SessionProtocol(ids());
        protocol.onClientFrame(ClientId.PRIMARY, frame(LOGIN_ACK, empty()), true, true);
        protocol.onClientFrame(ClientId.SECONDARY, frame(LOGIN_ACK, empty()), false, true);
        protocol.onServerFrame(frame(CFG_FINISH_C, empty()), ClientId.PRIMARY, true);
        protocol.onClientFrame(ClientId.PRIMARY, frame(CFG_FINISH_S, empty()), true, true);
        protocol.onClientFrame(ClientId.SECONDARY, frame(CFG_FINISH_S, empty()), false, true);
        return protocol;
    }

    @Test
    void phases_advance_for_each_client_separately() throws IOException {
        SessionProtocol protocol = new SessionProtocol(ids());

        protocol.onClientFrame(ClientId.PRIMARY, frame(LOGIN_ACK, empty()), true, true);

        assertEquals(Phase.CONFIGURATION, protocol.phaseOut(ClientId.PRIMARY));
        assertEquals(Phase.LOGIN, protocol.phaseOut(ClientId.SECONDARY));
    }

    @Test
    void a_server_start_configuration_pulls_both_clients_back() throws IOException {
        SessionProtocol protocol = inGame();

        protocol.onServerFrame(frame(GAME_START_CONFIGURATION, empty()), ClientId.PRIMARY, true);

        assertEquals(Phase.CONFIGURATION, protocol.phaseIn(ClientId.PRIMARY));
        assertEquals(Phase.CONFIGURATION, protocol.phaseIn(ClientId.SECONDARY));
    }

    @Test
    void movement_by_the_active_client_mirrors_a_position_to_the_other_one() throws IOException {
        SessionProtocol protocol = inGame();

        Decision decision = protocol.onClientFrame(ClientId.PRIMARY, moveFrame(10.5, 64.0, -3.25, 90f, 12f), true, true);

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

    @Test
    void the_inactive_client_s_movement_mirrors_nothing() throws IOException {
        SessionProtocol protocol = inGame();

        Decision decision = protocol.onClientFrame(ClientId.SECONDARY, moveFrame(1, 2, 3, 0f, 0f), false, true);

        assertTrue(decision.extras().isEmpty());
        // relayToServer() stays true here — dropping an inactive client's frame is the
        // controller's job (task 5), not this class's; see Decision's javadoc.
    }

    @Test
    void an_ack_for_our_own_teleport_never_reaches_the_server() throws IOException {
        SessionProtocol protocol = inGame();
        byte[] ack = frame(GAME_ACCEPT_TELEPORT, Payloads.encode(ServerboundAcceptTeleportationPacket.STREAM_CODEC,
            new ServerboundAcceptTeleportationPacket(SessionProtocol.SYNTHETIC_TELEPORT_ID)));

        assertFalse(protocol.onClientFrame(ClientId.PRIMARY, ack, true, true).relayToServer());
        assertFalse(protocol.onClientFrame(ClientId.PRIMARY, ack, true, false).relayToServer(),
            "still dropped once only one client is left");
    }

    @Test
    void an_ack_for_a_real_teleport_is_relayed() throws IOException {
        SessionProtocol protocol = inGame();
        byte[] ack = frame(GAME_ACCEPT_TELEPORT, Payloads.encode(ServerboundAcceptTeleportationPacket.STREAM_CODEC,
            new ServerboundAcceptTeleportationPacket(4)));

        assertTrue(protocol.onClientFrame(ClientId.PRIMARY, ack, true, true).relayToServer());
    }

    @Test
    void one_pong_reaches_the_server_per_ping() throws IOException {
        SessionProtocol protocol = inGame();
        protocol.onServerFrame(frame(GAME_PING, Payloads.encode(
            net.minecraft.network.protocol.common.ClientboundPingPacket.STREAM_CODEC,
            new net.minecraft.network.protocol.common.ClientboundPingPacket(77))), ClientId.PRIMARY, true);

        byte[] pong = frame(GAME_PONG, Payloads.encode(ServerboundPongPacket.STREAM_CODEC, new ServerboundPongPacket(77)));

        assertFalse(protocol.onClientFrame(ClientId.SECONDARY, pong, false, true).relayToServer());
        assertTrue(protocol.onClientFrame(ClientId.PRIMARY, pong, true, true).relayToServer());
    }

    @Test
    void handover_answers_the_keep_alive_the_new_active_client_already_answered() throws IOException {
        SessionProtocol protocol = inGame();
        protocol.onServerFrame(frame(GAME_KEEP_ALIVE_C, Payloads.encode(
            net.minecraft.network.protocol.common.ClientboundKeepAlivePacket.STREAM_CODEC,
            new net.minecraft.network.protocol.common.ClientboundKeepAlivePacket(12345L))), ClientId.PRIMARY, true);
        protocol.onClientFrame(ClientId.SECONDARY, frame(GAME_KEEP_ALIVE_S,
            Payloads.encode(ServerboundKeepAlivePacket.STREAM_CODEC, new ServerboundKeepAlivePacket(12345L))), false, true);

        List<Outbound> resync = protocol.onControlChange(ClientId.SECONDARY);

        Outbound answer = resync.get(0);
        assertEquals(Destination.SERVER, answer.destination());
        assertEquals(GAME_KEEP_ALIVE_S, answer.packet().id());
        assertEquals(12345L, Payloads.decode(ServerboundKeepAlivePacket.STREAM_CODEC, answer.packet().payload()).getId());
    }

    @Test
    void closing_a_container_is_echoed_to_the_other_client() throws IOException {
        SessionProtocol protocol = inGame();
        byte[] close = frame(GAME_CONTAINER_CLOSE_S,
            Payloads.encode(ServerboundContainerClosePacket.STREAM_CODEC, new ServerboundContainerClosePacket(4)));

        Decision decision = protocol.onClientFrame(ClientId.PRIMARY, close, true, true);

        assertTrue(decision.relayToServer());
        assertEquals(1, decision.extras().size());
        assertEquals(Destination.SECONDARY, decision.extras().get(0).destination());
        assertEquals(GAME_CONTAINER_CLOSE_C, decision.extras().get(0).packet().id());
    }

    @Test
    void handover_closes_a_container_the_server_still_believes_is_open() throws IOException {
        SessionProtocol protocol = inGame();
        // ClientboundOpenScreenPacket's payload begins with the container id as a varint
        protocol.onServerFrame(frame(GAME_OPEN_SCREEN, new byte[] {9, 1, 0, 0}), ClientId.PRIMARY, true);

        List<Outbound> resync = protocol.onControlChange(ClientId.SECONDARY);

        assertTrue(resync.stream().anyMatch(o -> o.destination() == Destination.SERVER
            && o.packet().id() == GAME_CONTAINER_CLOSE_S));
        assertEquals(2, resync.stream().filter(o -> o.packet().id() == GAME_CONTAINER_CLOSE_C).count(),
            "both clients are told to close it");
    }

    @Test
    void handover_restores_the_new_active_client_s_slot_and_input() throws IOException {
        SessionProtocol protocol = inGame();
        protocol.onClientFrame(ClientId.PRIMARY, frame(GAME_SET_CARRIED,
            Payloads.encode(ServerboundSetCarriedItemPacket.STREAM_CODEC, new ServerboundSetCarriedItemPacket(0))), true, true);
        protocol.onClientFrame(ClientId.SECONDARY, frame(GAME_SET_CARRIED,
            Payloads.encode(ServerboundSetCarriedItemPacket.STREAM_CODEC, new ServerboundSetCarriedItemPacket(7))), false, true);
        protocol.onClientFrame(ClientId.SECONDARY, frame(GAME_PLAYER_INPUT,
            Payloads.encode(ServerboundPlayerInputPacket.STREAM_CODEC,
                new ServerboundPlayerInputPacket(new Input(true, false, false, false, false, true, false)))), false, true);

        List<Outbound> resync = protocol.onControlChange(ClientId.SECONDARY);

        Outbound slot = resync.stream().filter(o -> o.packet().id() == GAME_SET_CARRIED).findFirst().orElseThrow();
        assertEquals(7, Payloads.decode(ServerboundSetCarriedItemPacket.STREAM_CODEC, slot.packet().payload()).getSlot());

        Outbound input = resync.stream().filter(o -> o.packet().id() == GAME_PLAYER_INPUT).findFirst().orElseThrow();
        assertTrue(Payloads.decode(ServerboundPlayerInputPacket.STREAM_CODEC, input.packet().payload()).input().shift());
    }

    @Test
    void handover_replays_the_new_active_client_s_last_movement() throws IOException {
        SessionProtocol protocol = inGame();
        protocol.onClientFrame(ClientId.SECONDARY, moveFrame(8.0, 70.0, 8.0, 45f, 0f), false, true);

        List<Outbound> resync = protocol.onControlChange(ClientId.SECONDARY);

        assertTrue(resync.stream().anyMatch(o -> o.destination() == Destination.SERVER
            && o.packet().id() == GAME_MOVE_POS_ROT));
    }
}
