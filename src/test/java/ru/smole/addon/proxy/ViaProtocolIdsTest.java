package ru.smole.addon.proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.common.CommonPacketTypes;
import net.minecraft.network.protocol.game.GamePacketTypes;
import net.minecraft.network.protocol.login.LoginPacketTypes;
import org.junit.jupiter.api.Test;

/**
 * The half of the ViaVersion bridge that can be tested without ViaVersion: the names the
 * proxy asks for, and what it does with an answer it does not get. The reflective half is
 * exercised only by a client that actually has ViaFabricPlus installed.
 */
class ViaProtocolIdsTest {

    /** Whatever a version renumbers, ViaVersion keeps Mojang's name for the packet. */
    @Test
    void packets_are_asked_for_by_mojangs_own_name() {
        assertEquals("PLAYER_POSITION", ViaProtocolIds.viaName(GamePacketTypes.CLIENTBOUND_PLAYER_POSITION));
        assertEquals("KEEP_ALIVE", ViaProtocolIds.viaName(CommonPacketTypes.SERVERBOUND_KEEP_ALIVE));
        assertEquals("LOGIN_ACKNOWLEDGED", ViaProtocolIds.viaName(LoginPacketTypes.SERVERBOUND_LOGIN_ACKNOWLEDGED));
    }

    @Test
    void an_answered_lookup_becomes_the_table_the_session_reads() {
        Optional<ProtocolIds> ids = ViaProtocolIds.build(
            (protocol, flow, name) -> name.length(), ProtocolFixtures.ids());

        assertTrue(ids.isPresent());
        assertEquals("PLAYER_POSITION".length(),
            ids.get().id(ConnectionProtocol.PLAY, GamePacketTypes.CLIENTBOUND_PLAYER_POSITION));
        assertEquals("KEEP_ALIVE".length(),
            ids.get().id(ConnectionProtocol.CONFIGURATION, CommonPacketTypes.CLIENTBOUND_KEEP_ALIVE));
    }

    /**
     * A play packet this version does not know is the end of it: every id past the login
     * decides whether a frame is acted on, and guessing one acts on the wrong packet.
     */
    @Test
    void a_play_packet_the_version_does_not_have_gives_up() {
        Optional<ProtocolIds> ids = ViaProtocolIds.build(
            (protocol, flow, name) -> name.equals("PLAYER_POSITION") ? null : name.length(),
            ProtocolFixtures.ids());

        assertTrue(ids.isEmpty(), "a missing play id was papered over");
    }

    /** Handshake and login ids have not moved since 1.20.5, and the login sequence leans on it. */
    @Test
    void a_login_packet_the_version_does_not_name_falls_back_to_this_build() {
        Optional<ProtocolIds> ids = ViaProtocolIds.build(
            (protocol, flow, name) -> name.equals("LOGIN_ACKNOWLEDGED") ? null : name.length(),
            ProtocolFixtures.ids());

        assertTrue(ids.isPresent());
        assertEquals(ProtocolFixtures.LOGIN_ACK,
            ids.get().id(ConnectionProtocol.LOGIN, LoginPacketTypes.SERVERBOUND_LOGIN_ACKNOWLEDGED));
    }
}
