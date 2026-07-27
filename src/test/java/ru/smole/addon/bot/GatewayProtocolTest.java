package ru.smole.addon.bot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import org.junit.jupiter.api.Test;

/** Every judgement the gateway makes lives here, so every judgement is tested here. */
class GatewayProtocolTest {

    private static final String TOKEN = "tok";

    private static GatewayProtocol fresh() {
        return new GatewayProtocol(TOKEN);
    }

    private static String hello(long interval) {
        return "{\"op\":10,\"d\":{\"heartbeat_interval\":" + interval + "}}";
    }

    private static String ready(String session, String resumeUrl, String... guildIds) {
        StringBuilder guilds = new StringBuilder("[");
        for (int i = 0; i < guildIds.length; i++) {
            if (i > 0) guilds.append(',');
            guilds.append("{\"id\":\"").append(guildIds[i]).append("\",\"unavailable\":true}");
        }
        guilds.append(']');
        return "{\"op\":0,\"s\":1,\"t\":\"READY\",\"d\":{\"session_id\":\"" + session
            + "\",\"resume_gateway_url\":\"" + resumeUrl + "\",\"guilds\":" + guilds + "}}";
    }

    private static JsonObject sent(GatewayProtocol.Action action) {
        return JsonParser.parseString(((GatewayProtocol.Action.Send) action).json()).getAsJsonObject();
    }

    @Test
    void hello_schedules_the_heartbeat_and_identifies_with_no_intents() {
        List<GatewayProtocol.Action> out = fresh().onMessage(hello(41250));

        assertEquals(2, out.size());
        assertEquals(41250L, ((GatewayProtocol.Action.ScheduleHeartbeat) out.get(0)).intervalMs());

        JsonObject identify = sent(out.get(1));
        assertEquals(2, identify.get("op").getAsInt());
        assertEquals(TOKEN, identify.getAsJsonObject("d").get("token").getAsString());
        assertEquals(0, identify.getAsJsonObject("d").get("intents").getAsInt(),
            "we subscribe to no gateway events, so no privileged intent is ever needed");
    }

    @Test
    void hello_after_a_ready_resumes_instead_of_identifying() {
        GatewayProtocol p = fresh();
        p.onMessage(hello(41250));
        p.onMessage(ready("sess-1", "wss://resume.example"));

        JsonObject resume = sent(p.onMessage(hello(41250)).get(1));
        assertEquals(6, resume.get("op").getAsInt());
        assertEquals("sess-1", resume.getAsJsonObject("d").get("session_id").getAsString());
        assertEquals(1, resume.getAsJsonObject("d").get("seq").getAsInt());
    }

    @Test
    void ready_reports_the_session_and_every_guild() {
        GatewayProtocol p = fresh();
        p.onMessage(hello(41250));

        List<GatewayProtocol.Action> out = p.onMessage(ready("sess-1", "wss://r", "111", "222"));

        GatewayProtocol.Action.Ready r = assertInstanceOf(GatewayProtocol.Action.Ready.class, out.get(0));
        assertEquals("sess-1", r.sessionId());
        assertEquals("wss://r", r.resumeUrl());
        assertEquals(List.of("111", "222"), r.guildIds());
    }

    @Test
    void an_interaction_dispatch_is_handed_over_verbatim() {
        GatewayProtocol p = fresh();

        List<GatewayProtocol.Action> out = p.onMessage(
            "{\"op\":0,\"s\":7,\"t\":\"INTERACTION_CREATE\",\"d\":{\"id\":\"42\",\"type\":2}}");

        GatewayProtocol.Action.Interaction i =
            assertInstanceOf(GatewayProtocol.Action.Interaction.class, out.get(0));
        JsonObject d = JsonParser.parseString(i.json()).getAsJsonObject();
        assertEquals("42", d.get("id").getAsString());
        assertEquals(7, p.lastSequence());
    }

    @Test
    void a_dispatch_we_do_not_care_about_produces_nothing_but_still_stores_the_sequence() {
        GatewayProtocol p = fresh();
        assertTrue(p.onMessage("{\"op\":0,\"s\":9,\"t\":\"TYPING_START\",\"d\":{}}").isEmpty());
        assertEquals(9, p.lastSequence());
    }

    @Test
    void an_ack_clears_the_outstanding_heartbeat() {
        GatewayProtocol p = fresh();
        p.onMessage(hello(41250));
        p.onHeartbeatDue();
        assertTrue(p.awaitingAck());

        p.onMessage("{\"op\":11}");
        assertFalse(p.awaitingAck());
    }

    @Test
    void a_heartbeat_carries_the_last_sequence_and_null_before_the_first_one() {
        GatewayProtocol p = fresh();
        assertTrue(sent(p.onHeartbeatDue().get(0)).get("d").isJsonNull());

        p.onMessage("{\"op\":0,\"s\":4,\"t\":\"TYPING_START\",\"d\":{}}");
        p.onMessage("{\"op\":11}");
        assertEquals(4, sent(p.onHeartbeatDue().get(0)).get("d").getAsInt());
    }

    @Test
    void a_heartbeat_due_with_none_acked_means_the_connection_is_a_zombie() {
        GatewayProtocol p = fresh();
        p.onMessage(hello(41250));
        p.onMessage(ready("sess-1", "wss://r"));
        p.onHeartbeatDue();

        List<GatewayProtocol.Action> out = p.onHeartbeatDue();

        assertInstanceOf(GatewayProtocol.Action.ReconnectResume.class, out.get(0));
    }

    @Test
    void a_zombie_before_the_first_ready_has_no_session_to_resume_onto() {
        // Plausible during a Discord outage: IDENTIFY goes out, READY never comes back,
        // and the heartbeat times out. resumeUrl() is null here, so claiming a resume
        // would name a socket that does not exist.
        GatewayProtocol p = fresh();
        p.onMessage(hello(41250));
        p.onHeartbeatDue();

        List<GatewayProtocol.Action> out = p.onHeartbeatDue();

        assertInstanceOf(GatewayProtocol.Action.ReconnectFresh.class, out.get(0));
    }

    @Test
    void the_server_can_ask_for_a_heartbeat_out_of_band() {
        assertEquals(1, sent(fresh().onMessage("{\"op\":1,\"d\":null}").get(0)).get("op").getAsInt());
    }

    @Test
    void op_seven_reconnects_and_keeps_the_session() {
        GatewayProtocol p = fresh();
        p.onMessage(hello(41250));
        p.onMessage(ready("sess-1", "wss://r"));

        assertInstanceOf(GatewayProtocol.Action.ReconnectResume.class,
            p.onMessage("{\"op\":7}").get(0));
        assertEquals("sess-1", p.sessionId());
    }

    @Test
    void invalid_session_resumable_keeps_the_session() {
        GatewayProtocol p = fresh();
        p.onMessage(hello(41250));
        p.onMessage(ready("sess-1", "wss://r"));

        assertInstanceOf(GatewayProtocol.Action.ReconnectResume.class,
            p.onMessage("{\"op\":9,\"d\":true}").get(0));
        assertEquals("sess-1", p.sessionId());
    }

    @Test
    void invalid_session_not_resumable_throws_the_session_away() {
        GatewayProtocol p = fresh();
        p.onMessage(hello(41250));
        p.onMessage(ready("sess-1", "wss://r"));

        assertInstanceOf(GatewayProtocol.Action.ReconnectFresh.class,
            p.onMessage("{\"op\":9,\"d\":false}").get(0));
        assertNull(p.sessionId());
        assertNull(p.lastSequence());
    }

    @Test
    void an_ordinary_close_reconnects() {
        GatewayProtocol p = fresh();
        p.onMessage(hello(41250));
        p.onMessage(ready("sess-1", "wss://r"));

        assertInstanceOf(GatewayProtocol.Action.ReconnectResume.class,
            p.onClose(1006, "abnormal").get(0));
    }

    @Test
    void a_close_before_any_session_reconnects_fresh() {
        assertInstanceOf(GatewayProtocol.Action.ReconnectFresh.class,
            fresh().onClose(1006, "abnormal").get(0));
    }

    @Test
    void the_fatal_close_codes_stop_for_good() {
        for (int code : new int[] {4004, 4010, 4011, 4012, 4013, 4014}) {
            GatewayProtocol p = fresh();
            p.onMessage(hello(41250));
            p.onMessage(ready("sess-1", "wss://r"));

            List<GatewayProtocol.Action> out = p.onClose(code, "nope");

            assertInstanceOf(GatewayProtocol.Action.FatalStop.class, out.get(0),
                "close code " + code + " must never be retried");
            assertTrue(((GatewayProtocol.Action.FatalStop) out.get(0)).reason().contains(String.valueOf(code)));
        }
    }

    @Test
    void a_malformed_frame_is_ignored_rather_than_dropping_the_connection() {
        assertTrue(fresh().onMessage("not json at all").isEmpty());
        assertTrue(fresh().onMessage("{\"no-op-field\":1}").isEmpty());
        assertTrue(fresh().onMessage("[]").isEmpty());
        assertTrue(fresh().onMessage("{\"op\":\"x\"}").isEmpty());
    }

    @Test
    void reset_forgets_everything() {
        GatewayProtocol p = fresh();
        p.onMessage(hello(41250));
        p.onMessage(ready("sess-1", "wss://r"));
        p.onHeartbeatDue();

        p.reset();

        assertNull(p.sessionId());
        assertNull(p.resumeUrl());
        assertNull(p.lastSequence());
        assertFalse(p.awaitingAck());
    }
}
