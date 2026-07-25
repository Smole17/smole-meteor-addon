package ru.smole.addon.feature.superminer.webhook;

import java.util.EnumSet;
import java.util.Set;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Every judgement the webhook makes lives here, so every judgement is tested here. */
class WebhookDispatcherTest {

    private static final String URL = "https://discord.com/api/webhooks/1/abc";

    private static WebhookDispatcher.Config cfg(Set<NotifyKind> enabled) {
        return new WebhookDispatcher.Config(
            URL, "<@1>", Severity.WARN, enabled, true, true, false, 10);
    }

    private static WebhookDispatcher.Config all() {
        return cfg(EnumSet.allOf(NotifyKind.class));
    }

    private static NotifyEvent event(NotifyKind kind) {
        return NotifyEvent.of(kind, kind.label(), "detail");
    }

    // === the gate ==========================================================

    @Test
    void an_empty_url_means_the_whole_section_is_off() {
        WebhookDispatcher d = new WebhookDispatcher();
        WebhookDispatcher.Config c = new WebhookDispatcher.Config(
            "  ", "<@1>", Severity.WARN, EnumSet.allOf(NotifyKind.class), true, true, false, 10);
        assertFalse(d.decide(event(NotifyKind.DISCONNECT), c, 0L).send());
    }

    @Test
    void a_disabled_kind_never_sends() {
        WebhookDispatcher d = new WebhookDispatcher();
        WebhookDispatcher.Config c = cfg(EnumSet.of(NotifyKind.STATUS));
        assertFalse(d.decide(event(NotifyKind.DEATH), c, 0L).send());
        assertTrue(d.decide(event(NotifyKind.STATUS), c, 0L).send());
    }

    // === the rate limit, which is the reason this class exists ==============

    @Test
    void a_heartbeat_cannot_silence_an_alarm() {
        // The defect in the pre-existing implementation: one shared limit meant a
        // STATUS sent 40s before a kick swallowed the kick. Limits are per kind.
        WebhookDispatcher d = new WebhookDispatcher();
        assertTrue(d.decide(event(NotifyKind.STATUS), all(), 0L).send());
        assertTrue(d.decide(event(NotifyKind.DISCONNECT), all(), 40_000L).send());
    }

    @Test
    void one_rate_limited_kind_does_not_consume_another_kinds_window() {
        // The test above uses STATUS and DISCONNECT, and both have minIntervalMs == 0,
        // so both short-circuit before the per-kind map is ever consulted — collapsing
        // the EnumMap to a single shared long leaves it green. This one does not: both
        // kinds carry a real 60s window, so both go through the map, and 1s apart a
        // shared window would suppress the second. This is the class's entire reason
        // for existing; if this test goes, so does the guarantee.
        WebhookDispatcher d = new WebhookDispatcher();
        assertTrue(d.decide(event(NotifyKind.FAILSAFE), all(), 0L).send());
        assertTrue(d.decide(event(NotifyKind.LOW_HEALTH), all(), 1000L).send(),
            "LOW_HEALTH has its own window; FAILSAFE 1s earlier must not close it");
        // And each window is still enforced within its own kind.
        assertFalse(d.decide(event(NotifyKind.FAILSAFE), all(), 2000L).send());
        assertFalse(d.decide(event(NotifyKind.LOW_HEALTH), all(), 2000L).send());
    }

    @Test
    void a_flapping_detector_cannot_flood_its_own_channel() {
        WebhookDispatcher d = new WebhookDispatcher();
        int sent = 0;
        for (long t = 0; t < 60_000L; t += 1000L) {
            if (d.decide(event(NotifyKind.FAILSAFE), all(), t).send()) sent++;
        }
        assertEquals(1, sent, "FAILSAFE has a 60s window");
    }

    @Test
    void the_next_one_goes_out_once_the_window_has_passed() {
        WebhookDispatcher d = new WebhookDispatcher();
        assertTrue(d.decide(event(NotifyKind.FAILSAFE), all(), 0L).send());
        assertFalse(d.decide(event(NotifyKind.FAILSAFE), all(), 59_999L).send());
        assertTrue(d.decide(event(NotifyKind.FAILSAFE), all(), 60_000L).send());
    }

    @Test
    void a_suppressed_event_does_not_push_the_window_forward() {
        // Otherwise a detector firing every tick would hold the gate shut forever.
        WebhookDispatcher d = new WebhookDispatcher();
        d.decide(event(NotifyKind.FAILSAFE), all(), 0L);
        for (long t = 1000L; t < 60_000L; t += 1000L) d.decide(event(NotifyKind.FAILSAFE), all(), t);
        assertTrue(d.decide(event(NotifyKind.FAILSAFE), all(), 60_000L).send());
    }

    @Test
    void a_zero_window_kind_is_never_suppressed() {
        WebhookDispatcher d = new WebhookDispatcher();
        assertTrue(d.decide(event(NotifyKind.DEATH), all(), 0L).send());
        assertTrue(d.decide(event(NotifyKind.DEATH), all(), 1L).send());
    }

    @Test
    void reset_clears_the_limits_so_a_new_session_is_never_silenced() {
        WebhookDispatcher d = new WebhookDispatcher();
        d.decide(event(NotifyKind.FAILSAFE), all(), 0L);
        d.reset();
        assertTrue(d.decide(event(NotifyKind.FAILSAFE), all(), 1L).send());
    }

    // === the mention =======================================================

    @Test
    void a_ping_fires_only_at_or_above_the_threshold() {
        WebhookDispatcher d = new WebhookDispatcher();
        assertEquals("<@1>", d.decide(event(NotifyKind.DISCONNECT), all(), 0L).mention());
        assertEquals("", d.decide(event(NotifyKind.STATUS), all(), 0L).mention());
    }

    @Test
    void an_empty_mention_string_means_no_ping_at_any_severity() {
        WebhookDispatcher d = new WebhookDispatcher();
        WebhookDispatcher.Config c = new WebhookDispatcher.Config(
            URL, "", Severity.INFO, EnumSet.allOf(NotifyKind.class), true, true, false, 10);
        assertEquals("", d.decide(event(NotifyKind.DISCONNECT), c, 0L).mention());
    }

    // === screenshots and context ===========================================

    @Test
    void the_status_toggle_and_the_alert_toggle_are_independent() {
        WebhookDispatcher d = new WebhookDispatcher();
        WebhookDispatcher.Config statusOnly = new WebhookDispatcher.Config(
            URL, "", Severity.WARN, EnumSet.allOf(NotifyKind.class), true, false, false, 10);
        assertTrue(d.decide(event(NotifyKind.STATUS), statusOnly, 0L).withScreenshot());
        assertFalse(d.decide(event(NotifyKind.FAILSAFE), statusOnly, 0L).withScreenshot());
    }

    @Test
    void session_markers_never_carry_a_frame() {
        // They fire on toggle, when there is nothing yet to look at.
        WebhookDispatcher d = new WebhookDispatcher();
        assertFalse(d.decide(event(NotifyKind.SESSION_START), all(), 0L).withScreenshot());
        assertFalse(d.decide(event(NotifyKind.SESSION_END), all(), 0L).withScreenshot());
    }

    @Test
    void an_event_that_asked_for_no_frame_does_not_get_one() {
        WebhookDispatcher d = new WebhookDispatcher();
        assertFalse(d.decide(event(NotifyKind.STATUS).withoutScreenshot(), all(), 0L).withScreenshot());
    }

    @Test
    void the_inventory_frame_requires_a_game_frame_first() {
        WebhookDispatcher d = new WebhookDispatcher();
        WebhookDispatcher.Config invNoShots = new WebhookDispatcher.Config(
            URL, "", Severity.WARN, EnumSet.allOf(NotifyKind.class), false, false, true, 10);
        WebhookDispatcher.Decision decision = d.decide(event(NotifyKind.STATUS), invNoShots, 0L);
        assertFalse(decision.withScreenshot());
        assertFalse(decision.withInventory(), "no game frame means no inventory frame either");
    }

    @Test
    void chat_context_rides_along_with_alarms_but_not_with_routine_traffic() {
        WebhookDispatcher d = new WebhookDispatcher();
        assertTrue(d.decide(event(NotifyKind.CHAT_MENTION), all(), 0L).withChatContext());
        assertFalse(d.decide(event(NotifyKind.STATUS), all(), 0L).withChatContext());
    }

    @Test
    void zero_context_lines_turns_context_off_entirely() {
        WebhookDispatcher d = new WebhookDispatcher();
        WebhookDispatcher.Config noCtx = new WebhookDispatcher.Config(
            URL, "", Severity.WARN, EnumSet.allOf(NotifyKind.class), true, true, false, 0);
        assertFalse(d.decide(event(NotifyKind.CHAT_MENTION), noCtx, 0L).withChatContext());
    }
}
