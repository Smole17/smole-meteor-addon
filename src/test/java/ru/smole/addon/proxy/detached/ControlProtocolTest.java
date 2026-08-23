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

    /** The OFF state (listening=false) exercises a different branch of parseStatus than the ON state. */
    @Test
    void the_off_state_survives_the_round_trip() {
        ProxyState state = ProxyState.OFF
            .withClient(ClientId.PRIMARY, false)
            .withActive(ClientId.SECONDARY)
            .withSession("", 0L);

        assertEquals(state, ControlProtocol.parseStatus(ControlProtocol.formatStatus(state)).orElseThrow());
    }

    /** Malformed status lines are refused, returning empty. */
    @Test
    void malformed_status_lines_return_empty() {
        assertTrue(ControlProtocol.parseStatus("ok status wrong").isEmpty());
        assertTrue(ControlProtocol.parseStatus("ok status listening=true").isEmpty());
        assertTrue(ControlProtocol.parseStatus("ok status listening=true primary=true secondary=false active=PRIMARY nickname= server=localhost").isEmpty());
        assertTrue(ControlProtocol.parseStatus("ok status listening=true primary=true secondary=false active=INVALID nickname= server=localhost startedAt=0").isEmpty());
        assertTrue(ControlProtocol.parseStatus("ok status listening=true primary=true secondary=false active=PRIMARY nickname= server=localhost startedAt=notanumber").isEmpty());
        assertTrue(ControlProtocol.parseStatus("ok status listening=true primary=true secondary=false active=PRIMARY nickname=x server=localhost").isEmpty());
        assertTrue(ControlProtocol.parseStatus("not ok status listening=true primary=true secondary=false active=PRIMARY nickname= server=localhost startedAt=0").isEmpty());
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

    /** Event fields are normalized by the compact constructor per kind: ENDED forces PRIMARY, others force empty reason. */
    @Test
    void event_fields_are_normalised_per_kind_by_the_compact_constructor() {
        ControlProtocol.Event ended_with_secondary = new ControlProtocol.Event(ControlProtocol.Event.Kind.ENDED, ClientId.SECONDARY, "closed");
        ControlProtocol.Event joined_with_reason = new ControlProtocol.Event(ControlProtocol.Event.Kind.JOINED, ClientId.SECONDARY, "player entered");
        ControlProtocol.Event left_with_reason = new ControlProtocol.Event(ControlProtocol.Event.Kind.LEFT, ClientId.PRIMARY, "player left");

        assertEquals(ClientId.PRIMARY, ended_with_secondary.client());
        assertEquals("closed", ended_with_secondary.reason());
        assertEquals(ClientId.SECONDARY, joined_with_reason.client());
        assertEquals("", joined_with_reason.reason());
        assertEquals(ClientId.PRIMARY, left_with_reason.client());
        assertEquals("", left_with_reason.reason());
    }
}
