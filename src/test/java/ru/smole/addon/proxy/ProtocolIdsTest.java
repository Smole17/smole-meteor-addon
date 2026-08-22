package ru.smole.addon.proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.PacketType;
import net.minecraft.network.protocol.common.CommonPacketTypes;
import net.minecraft.network.protocol.game.GamePacketTypes;
import org.junit.jupiter.api.Test;

class ProtocolIdsTest {

    /** A stand-in for a bound protocol, so the test never boots Minecraft's registries. */
    private record FakeDetails(ConnectionProtocol id, PacketFlow flow, Map<PacketType<?>, Integer> packets)
        implements ProtocolInfo.Details {

        @Override
        public void listPackets(ProtocolInfo.Details.PacketVisitor visitor) {
            packets.forEach(visitor::accept);
        }
    }

    private static ProtocolInfo.Details details(ConnectionProtocol protocol, Map<PacketType<?>, Integer> packets) {
        return new FakeDetails(protocol, PacketFlow.CLIENTBOUND, packets);
    }

    @Test
    void collects_ids_from_a_protocol_listing() {
        Map<ConnectionProtocol, Map<PacketType<?>, Integer>> table = new HashMap<>();
        ProtocolIds.collect(details(ConnectionProtocol.PLAY, Map.of(
            GamePacketTypes.CLIENTBOUND_PLAYER_POSITION, 65,
            CommonPacketTypes.CLIENTBOUND_PING, 54)), table);

        ProtocolIds ids = new ProtocolIds(table);
        assertEquals(65, ids.id(ConnectionProtocol.PLAY, GamePacketTypes.CLIENTBOUND_PLAYER_POSITION));
        assertEquals(54, ids.id(ConnectionProtocol.PLAY, CommonPacketTypes.CLIENTBOUND_PING));
    }

    @Test
    void the_same_type_keeps_a_separate_id_per_protocol() {
        Map<ConnectionProtocol, Map<PacketType<?>, Integer>> table = new HashMap<>();
        ProtocolIds.collect(details(ConnectionProtocol.CONFIGURATION,
            Map.of(CommonPacketTypes.CLIENTBOUND_KEEP_ALIVE, 4)), table);
        ProtocolIds.collect(details(ConnectionProtocol.PLAY,
            Map.of(CommonPacketTypes.CLIENTBOUND_KEEP_ALIVE, 38)), table);

        ProtocolIds ids = new ProtocolIds(table);
        assertEquals(4, ids.id(ConnectionProtocol.CONFIGURATION, CommonPacketTypes.CLIENTBOUND_KEEP_ALIVE));
        assertEquals(38, ids.id(ConnectionProtocol.PLAY, CommonPacketTypes.CLIENTBOUND_KEEP_ALIVE));
    }

    @Test
    void an_unknown_type_is_reported_by_name() {
        Map<ConnectionProtocol, Map<PacketType<?>, Integer>> table = new HashMap<>();
        ProtocolIds.collect(details(ConnectionProtocol.PLAY,
            Map.of(GamePacketTypes.CLIENTBOUND_PLAYER_POSITION, 65)), table);
        ProtocolIds ids = new ProtocolIds(table);

        assertTrue(ids.has(ConnectionProtocol.PLAY, GamePacketTypes.CLIENTBOUND_PLAYER_POSITION));
        assertFalse(ids.has(ConnectionProtocol.PLAY, CommonPacketTypes.CLIENTBOUND_PING));

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
            () -> ids.id(ConnectionProtocol.PLAY, CommonPacketTypes.CLIENTBOUND_PING));
        assertTrue(thrown.getMessage().contains("ping"), thrown.getMessage());
    }

    @Test
    void every_required_entry_is_listed_once() {
        assertEquals(ProtocolIds.REQUIRED.size(), Set.copyOf(ProtocolIds.REQUIRED).size());
    }

    @Test
    void the_two_clients_are_each_other_s_opposite() {
        assertEquals(ClientId.SECONDARY, ClientId.PRIMARY.opposite());
        assertEquals(ClientId.PRIMARY, ClientId.SECONDARY.opposite());
    }
}
