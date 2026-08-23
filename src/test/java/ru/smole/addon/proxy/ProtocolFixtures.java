package ru.smole.addon.proxy;

import java.io.IOException;
import java.util.EnumMap;
import java.util.Map;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.PacketType;
import net.minecraft.network.protocol.common.CommonPacketTypes;
import net.minecraft.network.protocol.configuration.ConfigurationPacketTypes;
import net.minecraft.network.protocol.game.GamePacketTypes;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.login.LoginPacketTypes;

/**
 * A protocol table with made-up but stable ids, so tests never boot the game's registries.
 *
 * <p>Every builder takes the compression threshold the session is running at, because that is
 * what decides the shape of a frame on the wire: below it, {@link FrameCodec} still prefixes a
 * zero data-length, and {@code peekId}, {@code decode} and {@code encode} all take a different
 * branch. Tests that assert on behaviour run at both {@link FrameCodec#NO_COMPRESSION} and the
 * vanilla default of 256.
 */
final class ProtocolFixtures {

    /** Vanilla's default {@code network-compression-threshold}; every real server sets one. */
    static final int VANILLA_THRESHOLD = 256;

    static final int LOGIN_ACK = 3;
    static final int CFG_FINISH_S = 3;
    static final int CFG_FINISH_C = 3;
    static final int CFG_PING = 5;
    static final int CFG_PONG = 6;
    static final int CFG_KEEP_ALIVE_C = 7;
    static final int CFG_KEEP_ALIVE_S = 8;
    static final int GAME_CONFIG_ACK = 15;
    static final int GAME_ACCEPT_TELEPORT = 0;
    static final int GAME_MOVE_POS = 29;
    static final int GAME_MOVE_POS_ROT = 30;
    static final int GAME_MOVE_ROT = 31;
    static final int GAME_POSITION = 65;
    static final int GAME_PING = 54;
    static final int GAME_PONG = 44;
    static final int GAME_KEEP_ALIVE_C = 38;
    static final int GAME_KEEP_ALIVE_S = 26;
    static final int GAME_CONTAINER_CLOSE_C = 17;
    static final int GAME_CONTAINER_CLOSE_S = 18;
    static final int GAME_OPEN_SCREEN = 51;
    static final int GAME_SET_CARRIED = 60;
    static final int GAME_PLAYER_INPUT = 40;
    static final int GAME_START_CONFIGURATION = 111;
    static final int GAME_CHAT = 6;

    private ProtocolFixtures() {
    }

    static ProtocolIds ids() {
        Map<ConnectionProtocol, Map<PacketType<?>, Integer>> table = new EnumMap<>(ConnectionProtocol.class);
        table.put(ConnectionProtocol.LOGIN, Map.of(
            LoginPacketTypes.SERVERBOUND_LOGIN_ACKNOWLEDGED, LOGIN_ACK));
        table.put(ConnectionProtocol.CONFIGURATION, Map.of(
            ConfigurationPacketTypes.SERVERBOUND_FINISH_CONFIGURATION, CFG_FINISH_S,
            ConfigurationPacketTypes.CLIENTBOUND_FINISH_CONFIGURATION, CFG_FINISH_C,
            CommonPacketTypes.CLIENTBOUND_PING, CFG_PING,
            CommonPacketTypes.SERVERBOUND_PONG, CFG_PONG,
            CommonPacketTypes.CLIENTBOUND_KEEP_ALIVE, CFG_KEEP_ALIVE_C,
            CommonPacketTypes.SERVERBOUND_KEEP_ALIVE, CFG_KEEP_ALIVE_S));
        table.put(ConnectionProtocol.PLAY, Map.ofEntries(
            Map.entry(GamePacketTypes.SERVERBOUND_CONFIGURATION_ACKNOWLEDGED, GAME_CONFIG_ACK),
            Map.entry(GamePacketTypes.SERVERBOUND_ACCEPT_TELEPORTATION, GAME_ACCEPT_TELEPORT),
            Map.entry(GamePacketTypes.SERVERBOUND_MOVE_PLAYER_POS, GAME_MOVE_POS),
            Map.entry(GamePacketTypes.SERVERBOUND_MOVE_PLAYER_POS_ROT, GAME_MOVE_POS_ROT),
            Map.entry(GamePacketTypes.SERVERBOUND_MOVE_PLAYER_ROT, GAME_MOVE_ROT),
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

    static byte[] frame(int threshold, int id, byte[] payload) {
        return FrameCodec.encode(new PacketData(id, payload), threshold);
    }

    static byte[] empty() {
        return new byte[0];
    }

    static byte[] moveFrame(int threshold, double x, double y, double z, float yaw, float pitch) {
        return frame(threshold, GAME_MOVE_POS_ROT, Payloads.encode(ServerboundMovePlayerPacket.PosRot.STREAM_CODEC,
            new ServerboundMovePlayerPacket.PosRot(x, y, z, yaw, pitch, true, false)));
    }

    /** A protocol at the given compression threshold, both clients still in login. */
    static SessionProtocol inLogin(int threshold) {
        SessionProtocol protocol = new SessionProtocol(ids());
        protocol.setThreshold(threshold);
        return protocol;
    }

    /** Both clients walked from login into play, the way a real session arrives there. */
    static SessionProtocol inGame(int threshold) throws IOException {
        SessionProtocol protocol = inLogin(threshold);
        protocol.onClientFrame(ClientId.PRIMARY, frame(threshold, LOGIN_ACK, empty()), true, true);
        protocol.onClientFrame(ClientId.SECONDARY, frame(threshold, LOGIN_ACK, empty()), false, true);
        protocol.onServerFrame(frame(threshold, CFG_FINISH_C, empty()), ClientId.PRIMARY, true);
        protocol.onClientFrame(ClientId.PRIMARY, frame(threshold, CFG_FINISH_S, empty()), true, true);
        protocol.onClientFrame(ClientId.SECONDARY, frame(threshold, CFG_FINISH_S, empty()), false, true);
        return protocol;
    }
}
