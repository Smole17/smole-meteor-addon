package ru.smole.addon.proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import net.minecraft.SharedConstants;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.PacketType;
import net.minecraft.network.protocol.common.CommonPacketTypes;
import net.minecraft.network.protocol.game.GamePacketTypes;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ProtocolIdsTest {

    /**
     * Reading the real protocol templates touches every packet class's static initialiser,
     * and those want the game's registries. This is the only test in the package that boots
     * them; everything else runs against {@link ProtocolFixtures}.
     */
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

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

    /**
     * The branch's central claim: ids come out of the game's own protocol definitions, so
     * there is no per-version table to keep. If a {@code (protocol, type)} pair were wrong,
     * the first symptom without this test would be an IllegalStateException in a user's face
     * the moment the module was enabled.
     */
    @Test
    void every_required_packet_resolves_on_the_running_version() {
        ProtocolIds ids = ProtocolIds.ofRunningVersion();

        for (ProtocolIds.Required required : ProtocolIds.REQUIRED) {
            assertTrue(ids.has(required.protocol(), required.type()),
                required.protocol().id() + "/" + required.type().id());
        }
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
