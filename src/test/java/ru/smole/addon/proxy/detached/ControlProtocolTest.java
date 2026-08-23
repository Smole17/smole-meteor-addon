package ru.smole.addon.proxy.detached;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import ru.smole.addon.proxy.ClientId;
import ru.smole.addon.proxy.ProxyState;

class ControlProtocolTest {

    @Test
    void commands_are_read_back_and_anything_else_is_refused() {
        assertEquals(Optional.of(ControlProtocol.Command.STATUS), ControlProtocol.parseCommand("status"));
        assertEquals(Optional.of(ControlProtocol.Command.QUIT), ControlProtocol.parseCommand(" QUIT "));
        assertTrue(ControlProtocol.parseCommand("rm -rf").isEmpty());
        assertTrue(ControlProtocol.parseCommand("").isEmpty());
    }

    @Test
    void a_snapshot_survives_the_round_trip() {
        ProxyState state = ProxyState.listening("hothawk.net")
            .withClient(ClientId.PRIMARY, true)
            .withActive(ClientId.SECONDARY)
            .withSession("L1st1k_Chaya", 1724457600000L);

        ProxyState back = ControlProtocol.parseStatus(ControlProtocol.formatStatus(state)).orElseThrow();

        assertEquals(state, back);
    }

    /** A session with no client yet has an empty nickname, which is the value most likely to be dropped. */
    @Test
    void an_empty_nickname_survives_the_round_trip() {
        ProxyState state = ProxyState.listening("hothawk.net");

        assertEquals(state, ControlProtocol.parseStatus(ControlProtocol.formatStatus(state)).orElseThrow());
    }

    @Test
    void events_survive_the_round_trip_including_a_reason_with_spaces() {
        ControlProtocol.Event joined =
            new ControlProtocol.Event(ControlProtocol.Event.Kind.JOINED, ClientId.PRIMARY, "");
        ControlProtocol.Event ended = new ControlProtocol.Event(
            ControlProtocol.Event.Kind.ENDED, ClientId.PRIMARY, "the server closed the connection");

        assertEquals(joined, ControlProtocol.parseEvent(ControlProtocol.formatEvent(joined)).orElseThrow());
        assertEquals(ended, ControlProtocol.parseEvent(ControlProtocol.formatEvent(ended)).orElseThrow());
        assertTrue(ControlProtocol.parseEvent("event nonsense").isEmpty());
    }
}
