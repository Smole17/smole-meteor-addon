package ru.smole.addon.feature.superminer.notify;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

public final class AlertNotifier {

    private static final Logger LOG = LogManager.getLogger(AlertNotifier.class);

    public interface Transport {
        void post(String url, String contentType, byte[] body, long nowMs);
    }

    public interface Context {
        List<String> chatContext(int lines);
        String footer();
        String isoTimestamp(long nowMs);
    }

    public record ImageQuality(int targetWidth, float quality, int maxBytes) {}

    private static final int QUEUE_LIMIT = 4;

    private final AlertDispatcher dispatcher;
    private final ScreenshotSource screenshots;
    private final Transport transport;
    private final Context context;
    private final Executor executor;
    private final Supplier<String> boundaries;

    private final Deque<Pending> queue = new ArrayDeque<>();
    private boolean capturing;

    private record Pending(NotifyEvent event, AlertDispatcher.Decision decision,
                           AlertDispatcher.Config cfg, ImageQuality quality, long nowMs,
                           List<String> chat, String footer, String isoTimestamp) {}

    public AlertNotifier(AlertDispatcher dispatcher, ScreenshotSource screenshots,
                           Transport transport, Context context, Executor executor,
                           Supplier<String> boundaries) {
        this.dispatcher = dispatcher;
        this.screenshots = screenshots;
        this.transport = transport;
        this.context = context;
        this.executor = executor;
        this.boundaries = boundaries;
    }

    public synchronized void post(NotifyEvent event, AlertDispatcher.Config cfg,
                                  ImageQuality quality, long nowMs) {
        AlertDispatcher.Decision decision = dispatcher.decide(event, cfg, nowMs);
        if (!decision.send()) return;
        publish(event, decision, cfg, quality, nowMs);
    }

    public synchronized void postNow(NotifyEvent event, AlertDispatcher.Config cfg,
                                     ImageQuality quality, long nowMs) {
        if (event == null || cfg == null) return;
        if (cfg.url() == null || cfg.url().isBlank()) return;

        AlertDispatcher.Decision decision = new AlertDispatcher.Decision(
            true, "", event.wantsScreenshot(),
            event.wantsScreenshot() && cfg.screenshotInventory(), false);
        publish(event, decision, cfg, quality, nowMs);
    }

    private void publish(NotifyEvent event, AlertDispatcher.Decision decision,
                         AlertDispatcher.Config cfg, ImageQuality quality, long nowMs) {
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
                if (weakest == null
                    || p.event().severity().ordinal() < weakest.event().severity().ordinal()) {
                    weakest = p;
                }
            }
            if (weakest != null
                && weakest.event().severity().ordinal() <= pending.event().severity().ordinal()) {
                queue.remove(weakest);
            } else {
                return;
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
                synchronized (AlertNotifier.this) {
                    capturing = false;
                }
                dispatch(next, game, inventory);
                synchronized (AlertNotifier.this) {
                    startNextCapture();
                }
            });
        } catch (Throwable t) {
            capturing = false;
            LOG.debug("SuperMiner notify: screenshot request failed, sending text only", t);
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
                LOG.debug("SuperMiner notify: dispatch failed", t);
            }
        });
    }

    private void send(Pending pending, ScreenshotSource.Frame game,
                      ScreenshotSource.Frame inventory) {
        List<MultipartBody.Part> parts = new ArrayList<>(2);
        List<String> names = new ArrayList<>(2);

        addImage(parts, names, game, "game.jpg", pending.quality());
        if (!names.isEmpty()) {
            addImage(parts, names, inventory, "inventory.jpg", pending.quality());
        }

        String json = DiscordEmbed.discord("", pending.decision().mention(),
            pending.event(), pending.chat(), pending.footer(), names,
            pending.isoTimestamp());

        if (parts.isEmpty()) {
            transport.post(pending.cfg().url(), "application/json",
                json.getBytes(StandardCharsets.UTF_8), pending.nowMs());
            return;
        }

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
                jpeg = JpegEncoder.encode(frame.argb(), frame.width(), frame.height(),
                    Math.max(320, quality.targetWidth() / 2), 0.5f);
                if (jpeg.length > quality.maxBytes()) {
                    LOG.debug(
                        "SuperMiner notify: {} still {} bytes after retry, sending text only",
                        fileName, jpeg.length);
                    return;
                }
            }

            parts.add(new MultipartBody.Part("files[" + parts.size() + "]", fileName,
                "image/jpeg", jpeg));
            names.add(fileName);
        } catch (Exception e) {
            LOG.debug("SuperMiner notify: could not encode {}", fileName, e);
        }
    }

    public synchronized void reset() {
        dispatcher.reset();
        queue.clear();
        capturing = false;
    }
}
