package ru.smole.addon.proxy;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.PacketType;
import net.minecraft.network.protocol.common.CommonPacketTypes;
import net.minecraft.network.protocol.configuration.ConfigurationPacketTypes;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.game.GamePacketTypes;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.handshake.HandshakePacketTypes;
import net.minecraft.network.protocol.handshake.HandshakeProtocols;
import net.minecraft.network.protocol.login.LoginPacketTypes;
import net.minecraft.network.protocol.login.LoginProtocols;

/**
 * Numeric packet ids for the version this client is built against, read out of the game's
 * own protocol definitions rather than a table. {@link ProtocolInfo.Details#listPackets}
 * hands over every {@code (PacketType, id)} pair a protocol declares, which is the whole
 * reason this port needs no per-version modules.
 */
public final class ProtocolIds {

    /** One packet the proxy resolves, in the phase it resolves it. */
    public record Required(ConnectionProtocol protocol, PacketType<?> type) {
    }

    /** Everything the proxy looks up. A version missing any of it stops a session at start. */
    public static final List<Required> REQUIRED = List.of(
        new Required(ConnectionProtocol.HANDSHAKING, HandshakePacketTypes.CLIENT_INTENTION),

        new Required(ConnectionProtocol.LOGIN, LoginPacketTypes.SERVERBOUND_HELLO),
        new Required(ConnectionProtocol.LOGIN, LoginPacketTypes.SERVERBOUND_LOGIN_ACKNOWLEDGED),
        new Required(ConnectionProtocol.LOGIN, LoginPacketTypes.CLIENTBOUND_HELLO),
        new Required(ConnectionProtocol.LOGIN, LoginPacketTypes.CLIENTBOUND_LOGIN_COMPRESSION),
        new Required(ConnectionProtocol.LOGIN, LoginPacketTypes.CLIENTBOUND_LOGIN_DISCONNECT),
        new Required(ConnectionProtocol.LOGIN, LoginPacketTypes.CLIENTBOUND_LOGIN_FINISHED),

        new Required(ConnectionProtocol.CONFIGURATION, ConfigurationPacketTypes.SERVERBOUND_FINISH_CONFIGURATION),
        new Required(ConnectionProtocol.CONFIGURATION, ConfigurationPacketTypes.CLIENTBOUND_FINISH_CONFIGURATION),
        new Required(ConnectionProtocol.CONFIGURATION, CommonPacketTypes.CLIENTBOUND_PING),
        new Required(ConnectionProtocol.CONFIGURATION, CommonPacketTypes.SERVERBOUND_PONG),
        new Required(ConnectionProtocol.CONFIGURATION, CommonPacketTypes.CLIENTBOUND_KEEP_ALIVE),
        new Required(ConnectionProtocol.CONFIGURATION, CommonPacketTypes.SERVERBOUND_KEEP_ALIVE),

        new Required(ConnectionProtocol.PLAY, GamePacketTypes.CLIENTBOUND_START_CONFIGURATION),
        new Required(ConnectionProtocol.PLAY, GamePacketTypes.CLIENTBOUND_PLAYER_POSITION),
        new Required(ConnectionProtocol.PLAY, GamePacketTypes.CLIENTBOUND_CONTAINER_CLOSE),
        new Required(ConnectionProtocol.PLAY, GamePacketTypes.CLIENTBOUND_OPEN_SCREEN),
        new Required(ConnectionProtocol.PLAY, GamePacketTypes.SERVERBOUND_CONFIGURATION_ACKNOWLEDGED),
        new Required(ConnectionProtocol.PLAY, GamePacketTypes.SERVERBOUND_ACCEPT_TELEPORTATION),
        new Required(ConnectionProtocol.PLAY, GamePacketTypes.SERVERBOUND_MOVE_PLAYER_POS),
        new Required(ConnectionProtocol.PLAY, GamePacketTypes.SERVERBOUND_MOVE_PLAYER_POS_ROT),
        new Required(ConnectionProtocol.PLAY, GamePacketTypes.SERVERBOUND_MOVE_PLAYER_ROT),
        new Required(ConnectionProtocol.PLAY, GamePacketTypes.SERVERBOUND_CONTAINER_CLOSE),
        new Required(ConnectionProtocol.PLAY, GamePacketTypes.SERVERBOUND_SET_CARRIED_ITEM),
        new Required(ConnectionProtocol.PLAY, GamePacketTypes.SERVERBOUND_PLAYER_INPUT),
        new Required(ConnectionProtocol.PLAY, CommonPacketTypes.CLIENTBOUND_PING),
        new Required(ConnectionProtocol.PLAY, CommonPacketTypes.SERVERBOUND_PONG),
        new Required(ConnectionProtocol.PLAY, CommonPacketTypes.CLIENTBOUND_KEEP_ALIVE),
        new Required(ConnectionProtocol.PLAY, CommonPacketTypes.SERVERBOUND_KEEP_ALIVE));

    private final Map<ConnectionProtocol, Map<PacketType<?>, Integer>> byProtocol;

    ProtocolIds(Map<ConnectionProtocol, Map<PacketType<?>, Integer>> byProtocol) {
        Map<ConnectionProtocol, Map<PacketType<?>, Integer>> copy = new EnumMap<>(ConnectionProtocol.class);
        byProtocol.forEach((protocol, packets) -> copy.put(protocol, Map.copyOf(packets)));
        this.byProtocol = copy;
    }

    /**
     * Reads the ids of the running version.
     *
     * @throws IllegalStateException naming every missing entry, rather than letting a session
     *     start with a lookup that would silently match the wrong packet
     */
    public static ProtocolIds ofRunningVersion() {
        Map<ConnectionProtocol, Map<PacketType<?>, Integer>> table = new EnumMap<>(ConnectionProtocol.class);
        collect(HandshakeProtocols.SERVERBOUND_TEMPLATE.details(), table);
        collect(LoginProtocols.SERVERBOUND_TEMPLATE.details(), table);
        collect(LoginProtocols.CLIENTBOUND_TEMPLATE.details(), table);
        collect(ConfigurationProtocols.SERVERBOUND_TEMPLATE.details(), table);
        collect(ConfigurationProtocols.CLIENTBOUND_TEMPLATE.details(), table);
        collect(GameProtocols.SERVERBOUND_TEMPLATE.details(), table);
        collect(GameProtocols.CLIENTBOUND_TEMPLATE.details(), table);

        ProtocolIds ids = new ProtocolIds(table);
        String missing = REQUIRED.stream()
            .filter(required -> !ids.has(required.protocol(), required.type()))
            .map(required -> required.protocol().id() + "/" + required.type().id())
            .collect(Collectors.joining(", "));
        if (!missing.isEmpty()) {
            throw new IllegalStateException("DualClient: this Minecraft version declares no " + missing);
        }
        return ids;
    }

    public static void collect(ProtocolInfo.Details details, Map<ConnectionProtocol, Map<PacketType<?>, Integer>> out) {
        Map<PacketType<?>, Integer> packets = out.computeIfAbsent(details.id(), key -> new HashMap<>());
        details.listPackets((type, id) -> packets.put(type, id));
    }

    public boolean has(ConnectionProtocol protocol, PacketType<?> type) {
        Map<PacketType<?>, Integer> packets = byProtocol.get(protocol);
        return packets != null && packets.containsKey(type);
    }

    public int id(ConnectionProtocol protocol, PacketType<?> type) {
        Map<PacketType<?>, Integer> packets = byProtocol.get(protocol);
        Integer id = packets == null ? null : packets.get(type);
        if (id == null) throw new IllegalStateException("DualClient: no " + protocol.id() + " id for " + type.id());
        return id;
    }
}
