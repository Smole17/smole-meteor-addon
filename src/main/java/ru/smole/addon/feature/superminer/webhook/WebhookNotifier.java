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

    /**
     * The ambient facts a message is decorated with.
     *
     * <p><b>Every method here is called on the game thread, from {@link #post}</b>, and
     * the answers are carried on the {@code Pending} record. Implementations read live
     * client state — the server entry, the player's profile, the chat ring — and
     * reading any of that from the send worker is a data race against the client thread
     * that writes it. It bit on the message that can least afford it: {@code DISCONNECT}
     * fires exactly as the client nulls {@code player} and {@code currentServerEntry},
     * so the footer either lost the server and account it exists to report, or NPEd on
     * the worker and was swallowed whole by {@link #dispatch}'s catch.
     */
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

    /** The event plus every ambient fact, resolved on the game thread in {@link #post}
     *  so that {@link #send} — which runs on a worker — only ever formats strings it was
     *  handed. See {@link Context}. */
    private record Pending(NotifyEvent event, WebhookDispatcher.Decision decision,
                           WebhookDispatcher.Config cfg, ImageQuality quality, long nowMs,
                           List<String> chat, String footer, String isoTimestamp) {}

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

    /**
     * Publish a fact. Called on the game thread by every caller today — including the
     * disconnect path, which reaches the module from {@code ClientConnection.tick()} via
     * {@code MinecraftClient.tick()}, not from netty. It stays {@code synchronized}
     * anyway: the lock is uncontended and free, and it is what makes the queue and the
     * {@code capturing} flag safe against the capture callback, which is the one thing
     * that genuinely re-enters this object.
     *
     * <p>The ambient context is resolved <em>here</em>, on the caller's thread, and
     * carried on the {@link Pending}. {@link #send} runs on a worker and must not read
     * client state — see {@link Context}.
     */
    public synchronized void post(NotifyEvent event, WebhookDispatcher.Config cfg,
                                  ImageQuality quality, long nowMs) {
        WebhookDispatcher.Decision decision = dispatcher.decide(event, cfg, nowMs);
        if (!decision.send()) return;

        List<String> chat = decision.withChatContext()
            ? context.chatContext(cfg.chatContextLines())
            : List.of();
        if (chat == null) chat = List.of();

        Pending pending = new Pending(event, decision, cfg, quality, nowMs,
            chat, context.footer(), context.isoTimestamp(nowMs));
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

        // Worker thread: every ambient value below was already resolved on the game
        // thread in post(). Do not reach back into `context` from here.
        String json = WebhookPayload.discord(BOT_NAME, pending.decision().mention(),
            pending.event(), pending.chat(), pending.footer(), names,
            pending.isoTimestamp());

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
                // One retry: half the width, floored at 320, and always at quality
                // 0.5. The floor only ever binds below 640 — between 320 and 640 the
                // retry is narrower than the first attempt but not by half, and only
                // under 320 would it come out wider. Every real preset (854 / 1280 /
                // 1920) is well clear of that, so the retry is a true halving. Beyond
                // it the text is what the operator actually needs; the picture is a
                // bonus.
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
