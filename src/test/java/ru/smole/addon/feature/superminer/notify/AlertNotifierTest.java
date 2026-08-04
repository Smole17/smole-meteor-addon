package ru.smole.addon.feature.superminer.notify;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The seam. What is worth testing here is the ordering: that a message still goes out
 * when the picture does not, and that a routine message cannot push an alarm out of
 * the queue.
 */
class AlertNotifierTest {

    private static final String URL = "https://discord.com/api/v10/channels/1/messages";
    private static final AlertNotifier.ImageQuality Q =
        new AlertNotifier.ImageQuality(64, 0.8f, 7_500_000);

    /** Records what was posted, as text so assertions read plainly. */
    private static final class FakeTransport implements AlertNotifier.Transport {
        final List<String> bodies = new ArrayList<>();
        final List<String> contentTypes = new ArrayList<>();

        @Override
        public void post(String url, String contentType, byte[] body, long nowMs) {
            bodies.add(new String(body, StandardCharsets.UTF_8));
            contentTypes.add(contentType);
        }
    }

    /** Hands out the capture callback so the test decides when — and whether — a
     *  frame arrives. */
    private static final class FakeShots implements ScreenshotSource {
        BiConsumer<Frame, Frame> pending;
        int requests;
        boolean lastWantedInventory;
        boolean throwOnRequest;

        @Override
        public void request(boolean withInventory, BiConsumer<Frame, Frame> callback) {
            requests++;
            lastWantedInventory = withInventory;
            if (throwOnRequest) throw new RuntimeException("capture backend unavailable");
            pending = callback;
        }

        void deliver(Frame game, Frame inventory) {
            BiConsumer<Frame, Frame> cb = pending;
            pending = null;
            cb.accept(game, inventory);
        }
    }

    private static final class FixedContext implements AlertNotifier.Context {
        @Override public List<String> chatContext(int lines) { return List.of("<Admin> stop"); }
        @Override public String footer() { return "server — Steve"; }
        @Override public String isoTimestamp(long nowMs) { return "2026-07-25T12:00:00.000Z"; }
    }

    private static ScreenshotSource.Frame frame(int w, int h) {
        return new ScreenshotSource.Frame(new int[w * h], w, h);
    }

    private static AlertDispatcher.Config cfg(boolean shots, boolean inventory) {
        return new AlertDispatcher.Config(URL, "<@1>", Severity.WARN,
            EnumSet.allOf(NotifyKind.class), shots, shots, inventory, 10);
    }

    private static AlertNotifier notifier(FakeShots shots, FakeTransport transport) {
        return new AlertNotifier(new AlertDispatcher(), shots, transport,
            new FixedContext(), Runnable::run, () -> "BOUND");
    }

    // === the plain path ====================================================

    @Test
    void a_text_only_event_goes_straight_out_without_asking_for_a_frame() {
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        notifier(shots, transport).post(
            NotifyEvent.of(NotifyKind.SESSION_START, "Started", "d"), cfg(true, false), Q, 0L);

        assertEquals(0, shots.requests, "session markers carry no frame");
        assertEquals(1, transport.bodies.size());
        assertTrue(transport.bodies.get(0).contains("\"title\":\"Started\""));
    }

    @Test
    void a_dropped_event_posts_nothing() {
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        AlertDispatcher.Config off = new AlertDispatcher.Config(
            "", "", Severity.WARN, EnumSet.allOf(NotifyKind.class), true, true, false, 10);
        notifier(shots, transport).post(NotifyEvent.of(NotifyKind.DEATH, "d", "d"), off, Q, 0L);
        assertTrue(transport.bodies.isEmpty());
    }

    // === the delivery invariant ============================================

    @Test
    void a_capture_that_fails_still_sends_the_text() {
        // The whole point of the feature is not going quiet when something happens.
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        notifier(shots, transport).post(
            NotifyEvent.of(NotifyKind.DEATH, "Died", "d"), cfg(true, false), Q, 0L);

        assertEquals(1, shots.requests);
        assertTrue(transport.bodies.isEmpty(), "nothing sent until the capture resolves");

        shots.deliver(null, null);

        assertEquals(1, transport.bodies.size());
        assertTrue(transport.bodies.get(0).contains("\"title\":\"Died\""));
        assertFalse(transport.bodies.get(0).contains("attachment://"));
    }

    @Test
    void a_request_that_throws_still_sends_the_text_and_does_not_wedge_the_queue() {
        // request() promises to call back exactly once; a synchronous throw breaks
        // that promise before the callback ever exists. The pending event must still
        // go out, and — the part that actually matters — the next post must not find
        // the queue permanently stuck behind it.
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        AlertNotifier n = notifier(shots, transport);

        shots.throwOnRequest = true;
        n.post(NotifyEvent.of(NotifyKind.DEATH, "Died", "d"), cfg(true, false), Q, 0L);

        assertEquals(1, transport.bodies.size());
        assertTrue(transport.bodies.get(0).contains("\"title\":\"Died\""));
        assertFalse(transport.bodies.get(0).contains("attachment://"));

        shots.throwOnRequest = false;
        n.post(NotifyEvent.of(NotifyKind.STATUS, "Status", "d"), cfg(true, false), Q, 1L);
        assertEquals(2, shots.requests, "the next post's capture must still be requested");
        shots.deliver(frame(8, 8), null);

        assertEquals(2, transport.bodies.size());
        assertTrue(transport.bodies.get(1).contains("\"title\":\"Status\""));
    }

    @Test
    void a_message_with_no_attachment_is_sent_as_plain_json() {
        // multipart carries image parts. With none to carry it is an envelope around a
        // body that could have been sent as itself, and `payload_json` is documented as
        // the companion to a file upload. Text-only alerts are the majority of alerts,
        // so this is the path that has to be unambiguous.
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        notifier(shots, transport).post(
            NotifyEvent.of(NotifyKind.SESSION_START, "Started", "d"), cfg(true, false), Q, 0L);

        assertEquals("application/json", transport.contentTypes.get(0));
        assertTrue(transport.bodies.get(0).startsWith("{"), transport.bodies.get(0));
        assertFalse(transport.bodies.get(0).contains("payload_json"));
    }

    @Test
    void a_capture_that_fails_falls_back_to_plain_json_too() {
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        notifier(shots, transport).post(
            NotifyEvent.of(NotifyKind.DEATH, "Died", "d"), cfg(true, false), Q, 0L);
        shots.deliver(null, null);

        assertEquals("application/json", transport.contentTypes.get(0));
        assertTrue(transport.bodies.get(0).contains("\"title\":\"Died\""));
    }

    @Test
    void a_successful_capture_is_attached_and_referenced_by_the_embed() {
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        notifier(shots, transport).post(
            NotifyEvent.of(NotifyKind.STATUS, "Status", "d"), cfg(true, false), Q, 0L);
        shots.deliver(frame(32, 16), null);

        String body = transport.bodies.get(0);
        assertTrue(body.contains("attachment://game.jpg"), body);
        assertTrue(body.contains("filename=\"game.jpg\""), body);
        assertTrue(body.contains("--BOUND"), body);
        assertEquals("multipart/form-data; boundary=BOUND", transport.contentTypes.get(0));
    }

    @Test
    void both_frames_are_attached_when_the_inventory_was_asked_for() {
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        notifier(shots, transport).post(
            NotifyEvent.of(NotifyKind.STATUS, "Status", "d"), cfg(true, true), Q, 0L);
        assertTrue(shots.lastWantedInventory);
        shots.deliver(frame(32, 16), frame(32, 16));

        String body = transport.bodies.get(0);
        assertTrue(body.contains("filename=\"game.jpg\""), body);
        assertTrue(body.contains("filename=\"inventory.jpg\""), body);
    }

    @Test
    void an_image_that_will_not_fit_is_abandoned_and_the_text_still_goes_out() {
        // Discord rejects an oversized attachment outright, taking the message with
        // it. Better a description with no picture than no message at all.
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        AlertNotifier.ImageQuality tiny = new AlertNotifier.ImageQuality(64, 0.8f, 10);
        new AlertNotifier(new AlertDispatcher(), shots, transport,
            new FixedContext(), Runnable::run, () -> "BOUND")
            .post(NotifyEvent.of(NotifyKind.STATUS, "Status", "d"), cfg(true, false), tiny, 0L);
        shots.deliver(frame(256, 256), null);

        String body = transport.bodies.get(0);
        assertTrue(body.contains("\"title\":\"Status\""), body);
        assertFalse(body.contains("attachment://"), body);
        assertFalse(body.contains("game.jpg"), body);
    }

    @Test
    void a_missing_inventory_frame_does_not_stop_the_game_frame() {
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        notifier(shots, transport).post(
            NotifyEvent.of(NotifyKind.STATUS, "Status", "d"), cfg(true, true), Q, 0L);
        shots.deliver(frame(32, 16), null);

        String body = transport.bodies.get(0);
        assertTrue(body.contains("filename=\"game.jpg\""), body);
        assertFalse(body.contains("inventory.jpg"), body);
    }

    // === the queue =========================================================

    @Test
    void a_second_event_waits_for_the_first_capture_rather_than_racing_it() {
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        AlertNotifier n = notifier(shots, transport);

        n.post(NotifyEvent.of(NotifyKind.STATUS, "first", "d"), cfg(true, false), Q, 0L);
        n.post(NotifyEvent.of(NotifyKind.STUCK, "second", "d"), cfg(true, false), Q, 1L);
        assertEquals(1, shots.requests, "captures are serialised");

        shots.deliver(frame(8, 8), null);
        assertEquals(2, shots.requests, "the queued one starts once the first resolves");
        shots.deliver(frame(8, 8), null);

        assertEquals(2, transport.bodies.size());
        assertTrue(transport.bodies.get(0).contains("first"));
        assertTrue(transport.bodies.get(1).contains("second"));
    }

    @Test
    void routine_traffic_is_evicted_before_an_alarm_when_the_queue_overflows() {
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        AlertNotifier n = notifier(shots, transport);

        // One in flight, then five more queued into a buffer of four.
        n.post(NotifyEvent.of(NotifyKind.STATUS, "inflight", "d"), cfg(true, false), Q, 0L);
        n.post(NotifyEvent.of(NotifyKind.STATUS, "s1", "d").withSeverity(Severity.INFO), cfg(true, false), Q, 1L);
        n.post(NotifyEvent.of(NotifyKind.LOW_HEALTH, "w1", "d"), cfg(true, false), Q, 2L);
        n.post(NotifyEvent.of(NotifyKind.STUCK, "w2", "d"), cfg(true, false), Q, 3L);
        n.post(NotifyEvent.of(NotifyKind.CHAT_MENTION, "w3", "d"), cfg(true, false), Q, 4L);
        n.post(NotifyEvent.of(NotifyKind.DISCONNECT, "critical", "d"), cfg(true, false), Q, 5L);

        for (int i = 0; i < 6 && shots.pending != null; i++) shots.deliver(frame(4, 4), null);

        String all = String.join("\n", transport.bodies);
        assertTrue(all.contains("\"title\":\"critical\""), "the alarm must survive: " + all);
        assertFalse(all.contains("\"title\":\"s1\""),
            "the lowest-severity queued entry is the one dropped: " + all);
        assertTrue(all.contains("\"title\":\"w3\""), "WARN entries outrank INFO and stay: " + all);
    }

    @Test
    void reset_clears_the_queue_and_the_rate_limits() {
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        AlertNotifier n = notifier(shots, transport);

        n.post(NotifyEvent.of(NotifyKind.FAILSAFE, "a", "d"), cfg(false, false), Q, 0L);
        assertEquals(1, transport.bodies.size());
        n.reset();
        n.post(NotifyEvent.of(NotifyKind.FAILSAFE, "b", "d"), cfg(false, false), Q, 1L);
        assertEquals(2, transport.bodies.size(), "the 60s FAILSAFE window was cleared");
    }

    // === postNow: a command-driven post no gate can swallow ===============
    //
    // These are about the bypass logic only, not the capture pipeline — that is
    // already covered above and postNow reuses it verbatim via publish(). Events
    // here are built .withoutScreenshot() so each call resolves synchronously
    // instead of parking behind a frame the test never delivers.

    @Test
    void post_now_ignores_the_rate_limit_window() {
        // Same kind twice inside its window: the second one must still be sent, because
        // the operator asked for it by hand and pacing is for automatic traffic only.
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        AlertNotifier n = notifier(shots, transport);

        n.postNow(NotifyEvent.of(NotifyKind.STATUS, "a", "").withoutScreenshot(), cfg(true, false), Q, 0L);
        n.postNow(NotifyEvent.of(NotifyKind.STATUS, "b", "").withoutScreenshot(), cfg(true, false), Q, 1L);

        assertEquals(2, transport.bodies.size());
    }

    @Test
    void post_now_ignores_the_enabled_set() {
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        AlertNotifier n = notifier(shots, transport);
        AlertDispatcher.Config nothingEnabled = new AlertDispatcher.Config(
            URL, "", Severity.WARN, EnumSet.noneOf(NotifyKind.class), true, true, false, 0);

        n.postNow(NotifyEvent.of(NotifyKind.STATUS, "a", "").withoutScreenshot(), nothingEnabled, Q, 0L);

        assertEquals(1, transport.bodies.size());
    }

    @Test
    void post_now_still_refuses_to_post_nowhere() {
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        AlertNotifier n = notifier(shots, transport);
        AlertDispatcher.Config noUrl = new AlertDispatcher.Config(
            "", "", Severity.WARN, EnumSet.allOf(NotifyKind.class), true, true, false, 0);

        n.postNow(NotifyEvent.of(NotifyKind.STATUS, "a", "").withoutScreenshot(), noUrl, Q, 0L);

        assertTrue(transport.bodies.isEmpty());
    }

    @Test
    void post_now_never_pings() {
        // A hand-typed command already has the operator's attention.
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        AlertNotifier n = notifier(shots, transport);
        AlertDispatcher.Config withMention = new AlertDispatcher.Config(
            URL, "<@1>", Severity.INFO, EnumSet.allOf(NotifyKind.class), true, true, false, 0);

        n.postNow(NotifyEvent.of(NotifyKind.DEATH, "a", "").withoutScreenshot(), withMention, Q, 0L);

        assertFalse(transport.bodies.get(0).contains("<@1>"));
    }

    // The two expressions above are unique to postNow and exercised nowhere else in
    // the class — the gating tests above deliberately avoid the capture pipeline, so
    // these two drive it, following the shape of a_successful_capture_is_attached...
    // and both_frames_are_attached... above: a real request(), a delivered frame,
    // then an assertion on the body that reaches transport.

    @Test
    void post_now_still_requests_a_capture_when_the_event_wants_one() {
        // event.wantsScreenshot() is true by default from NotifyEvent.of — postNow
        // must still run the capture pipeline for it, regardless of the config's own
        // screenshot toggles (both false here, and it happens anyway).
        FakeShots shots = new FakeShots();
        FakeTransport transport = new FakeTransport();
        notifier(shots, transport).postNow(
            NotifyEvent.of(NotifyKind.STATUS, "Status", "d"), cfg(false, false), Q, 0L);
        assertEquals(1, shots.requests);

        shots.deliver(frame(32, 16), null);

        String body = transport.bodies.get(0);
        assertTrue(body.contains("attachment://game.jpg"), body);
        assertTrue(body.contains("filename=\"game.jpg\""), body);
    }

    @Test
    void post_now_gates_the_inventory_frame_on_the_config() {
        // event.wantsScreenshot() && cfg.screenshotInventory() — proves the flag is
        // read the right way round, not just always on because the event wants a frame.
        FakeShots withInventory = new FakeShots();
        FakeTransport withInventoryBody = new FakeTransport();
        notifier(withInventory, withInventoryBody).postNow(
            NotifyEvent.of(NotifyKind.STATUS, "Status", "d"), cfg(false, true), Q, 0L);
        assertTrue(withInventory.lastWantedInventory);
        withInventory.deliver(frame(32, 16), frame(32, 16));

        String bodyWith = withInventoryBody.bodies.get(0);
        assertTrue(bodyWith.contains("filename=\"game.jpg\""), bodyWith);
        assertTrue(bodyWith.contains("filename=\"inventory.jpg\""), bodyWith);

        FakeShots withoutInventory = new FakeShots();
        FakeTransport withoutInventoryBody = new FakeTransport();
        notifier(withoutInventory, withoutInventoryBody).postNow(
            NotifyEvent.of(NotifyKind.STATUS, "Status", "d"), cfg(false, false), Q, 0L);
        assertFalse(withoutInventory.lastWantedInventory);
        withoutInventory.deliver(frame(32, 16), null);

        String bodyWithout = withoutInventoryBody.bodies.get(0);
        assertTrue(bodyWithout.contains("filename=\"game.jpg\""), bodyWithout);
        assertFalse(bodyWithout.contains("inventory.jpg"), bodyWithout);
    }
}
