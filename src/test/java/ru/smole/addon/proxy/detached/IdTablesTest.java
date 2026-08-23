package ru.smole.addon.proxy.detached;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import net.minecraft.SharedConstants;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.game.GamePacketTypes;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.smole.addon.proxy.ProtocolIds;

class IdTablesTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void a_table_is_read_back_as_the_ids_the_session_asks_for(@TempDir Path dir) throws Exception {
        ProtocolIds ids = ProtocolIds.ofRunningVersion();
        IdTables.write(dir, Map.of(774, ids));

        ProtocolIds back = IdTables.read(dir, 774).orElseThrow();

        assertEquals(ids.id(ConnectionProtocol.PLAY, GamePacketTypes.CLIENTBOUND_PLAYER_POSITION),
            back.id(ConnectionProtocol.PLAY, GamePacketTypes.CLIENTBOUND_PLAYER_POSITION));
        assertEquals(ids.id(ConnectionProtocol.LOGIN,
                net.minecraft.network.protocol.login.LoginPacketTypes.CLIENTBOUND_LOGIN_FINISHED),
            back.id(ConnectionProtocol.LOGIN,
                net.minecraft.network.protocol.login.LoginPacketTypes.CLIENTBOUND_LOGIN_FINISHED));
    }

    @Test
    void a_protocol_with_no_table_reads_as_nothing(@TempDir Path dir) throws Exception {
        IdTables.write(dir, Map.of(774, ProtocolIds.ofRunningVersion()));

        assertTrue(IdTables.read(dir, 999).isEmpty());
        assertTrue(IdTables.read(dir.resolve("empty"), 774).isEmpty());
    }

    /** A table missing one packet is not half-usable: the session would misread that packet. */
    @Test
    void an_incomplete_table_reads_as_nothing(@TempDir Path dir) throws Exception {
        IdTables.write(dir, Map.of(774, ProtocolIds.ofRunningVersion()));
        java.util.Properties properties = new java.util.Properties();
        try (var in = java.nio.file.Files.newInputStream(IdTables.file(dir))) {
            properties.load(in);
        }
        properties.remove("774.play/minecraft:player_position");
        try (var out = java.nio.file.Files.newOutputStream(IdTables.file(dir))) {
            properties.store(out, null);
        }

        assertEquals(Optional.empty(), IdTables.read(dir, 774));
    }
}
