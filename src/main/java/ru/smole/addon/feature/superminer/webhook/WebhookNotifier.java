package ru.smole.addon.feature.superminer.webhook;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * The one class SuperMiner talks to. Takes a fact, asks {@link WebhookDispatcher}
 * what to do with it, gets a frame if one is wanted, and hands the assembled body to
 * the transport on a worker thread.
 *
 * <p>Two invariants are worth the code they cost:
 *
 * <p><b>A missing picture never cancels a message.</b> Every capture path — success,
 * failure, timeout — ends in a send. The feature exists so the operator is not left
 * guessing; going quiet because a framebuffer was unavailable would defeat it exactly
 * when it matters.
 *
 * <p><b>Routine traffic cannot evict an alarm.</b> Captures are serialised, so events
 * arriving during one queue up. The buffer is bounded, and when it overflows the
 * lowest-severity entry goes — oldest first among equals — so a heartbeat can never
 * push out a disconnect.
 *
 * <p>Free of Minecraft: the frame source, the transport, the executor and the boundary
 * generator are all injected, which is what makes the ordering above testable.
 */
public final class WebhookNotifier {

    // A dedicated logger rather than SmoleAddon.LOG: that field shares a class with
    // SmoleAddon.CATEGORY, whose eager Items.TOTEM_OF_UNDYING reference requires a
    // bootstrapped Minecraft registry. Touching it here would drag that dependency
    // into the one class this package keeps deliberately free of Minecraft.
    private static final Logger LOG = LogManager.getLogger(WebhookNotifier.class);

    /** Where a finished body goes. */
    public interface Transport {
        void post(String url, String contentType, byte[] body, long nowMs);
    }

    /** The ambient facts a message is decorated with. */
    public interface Context {
        List<String> chatContext(int lines);
        String footer();
        String isoTimestamp(long nowMs);
    }

    /** Downscale target, JPEG quality, and the byte cap an attachment must fit under. */
    public record ImageQuality(int targetWidth, float quality, int maxBytes) {}

    private static final String BOT_NAME = "SuperMiner";
    private static final int QUEUE_LIMIT = 4;

    private final WebhookDispatcher dispatcher;
    private final ScreenshotSource screenshots;
    private final Transport transport;
    private final Context context;
    private final Executor executor;
    private final Supplier<String> boundaries;

    private final Deque<Pending> queue = new ArrayDeque<>();
    private boolean capturing;

    private record Pending(NotifyEvent event, WebhookDispatcher.Decision decision,
                           WebhookDispatcher.Config cfg, ImageQuality quality, long nowMs) {}

    public WebhookNotifier(WebhookDispatcher dispatcher, ScreenshotSource screenshots,
                           Transport transport, Context context, Executor executor,
                           Supplier<String> boundaries) {
        this.dispatcher = dispatcher;
        this.screenshots = screenshots;
        this.transport = transport;
        this.context = context;
        this.executor = executor;
        this.boundaries = boundaries;
    }

    /** Safe from any thread — the disconnect path arrives on netty. */
    public synchronized void post(NotifyEvent event, WebhookDispatcher.Config cfg,
                                  ImageQuality quality, long nowMs) {
        WebhookDispatcher.Decision decision = dispatcher.decide(event, cfg, nowMs);
        if (!decision.send()) return;

        Pending pending = new Pending(event, decision, cfg, quality, nowMs);
        if (!decision.withScreenshot()) {
            dispatch(pending, null, null);
            return;
        }
        enqueue(pending);
        startNextCapture();
    }

    private void enqueue(Pending pending) {
        if (queue.size() >= QUEUE_LIMIT) {
            Pending weakest = null;
            for (Pending p : queue) {
                // Strictly less-than keeps the oldest of equals as the victim.
                if (weakest == null
                    || p.event().severity().ordinal() < weakest.event().severity().ordinal()) {
                    weakest = p;
                }
            }
            if (weakest != null
                && weakest.event().severity().ordinal() <= pending.event().severity().ordinal()) {
                queue.remove(weakest);
            } else {
                return; // everything queued outranks the newcomer; drop the newcomer
            }
        }
        queue.addLast(pending);
    }

    private void startNextCapture() {
        if (capturing) return;
        Pending next = queue.pollFirst();
        if (next == null) return;
        capturing = true;
        try {
            screenshots.request(next.decision().withInventory(), (game, inventory) -> {
                synchronized (WebhookNotifier.this) {
                    capturing = false;
                }
                dispatch(next, game, inventory);
                synchronized (WebhookNotifier.this) {
                    startNextCapture();
                }
            });
        } catch (Throwable t) {
            // request() promises to invoke its callback exactly once; a synchronous
            // throw breaks that promise before the callback was ever handed out, so
            // capturing must be cleared here or the queue wedges shut forever — the
            // one failure mode this feature exists to prevent. Must not escape: the
            // caller may be the game thread.
            capturing = false;
            LOG.debug("SuperMiner webhook: screenshot request failed, sending text only", t);
            dispatch(next, null, null);
            startNextCapture();
        }
    }

    private void dispatch(Pending pending, ScreenshotSource.Frame game,
                          ScreenshotSource.Frame inventory) {
        executor.execute(() -> {
            try {
                send(pending, game, inventory);
            } catch (Throwable t) {
                LOG.debug("SuperMiner webhook: dispatch failed", t);
            }
        });
    }

    private void send(Pending pending, ScreenshotSource.Frame game,
                      ScreenshotSource.Frame inventory) {
        List<MultipartBody.Part> parts = new ArrayList<>(2);
        List<String> names = new ArrayList<>(2);

        // Encoding failure degrades to text rather than cancelling the message.
        addImage(parts, names, game, "game.jpg", pending.quality());
        if (!names.isEmpty()) {
            addImage(parts, names, inventory, "inventory.jpg", pending.quality());
        }

        List<String> chat = pending.decision().withChatContext()
            ? context.chatContext(pending.cfg().chatContextLines())
            : List.of();

        String json = WebhookPayload.discord(BOT_NAME, pending.decision().mention(),
            pending.event(), chat, context.footer(), names,
            context.isoTimestamp(pending.nowMs()));

        String boundary = boundaries.get();
        byte[] body = MultipartBody.build(boundary, json, parts);
        transport.post(pending.cfg().url(), MultipartBody.contentType(boundary), body,
            pending.nowMs());
    }

    private void addImage(List<MultipartBody.Part> parts, List<String> names,
                          ScreenshotSource.Frame frame, String fileName, ImageQuality quality) {
        if (frame == null) return;
        try {
            byte[] jpeg = JpegEncoder.encode(frame.argb(), frame.width(), frame.height(),
                quality.targetWidth(), quality.quality());

            if (jpeg.length > quality.maxBytes()) {
                // One retry: half the width, floored at 320 — for a targetWidth
                // already below 640 the floor wins and the retry is no narrower
                // (sometimes wider) than the first attempt, but it is always at
                // quality 0.5. Beyond that the text is what the operator actually
                // needs; the picture is a bonus.
                jpeg = JpegEncoder.encode(frame.argb(), frame.width(), frame.height(),
                    Math.max(320, quality.targetWidth() / 2), 0.5f);
                if (jpeg.length > quality.maxBytes()) {
                    LOG.debug(
                        "SuperMiner webhook: {} still {} bytes after retry, sending text only",
                        fileName, jpeg.length);
                    return;
                }
            }

            parts.add(new MultipartBody.Part("files[" + parts.size() + "]", fileName,
                "image/jpeg", jpeg));
            names.add(fileName);
        } catch (Exception e) {
            LOG.debug("SuperMiner webhook: could not encode {}", fileName, e);
        }
    }

    /** Forget the windows and the backlog — call on module toggle. */
    public synchronized void reset() {
        dispatcher.reset();
        queue.clear();
        capturing = false;
    }
}
