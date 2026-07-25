package ru.smole.addon.feature.superminer.webhook;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import ru.smole.addon.SmoleAddon;

/**
 * Posts a prepared body. Written against the JDK client rather than Meteor's
 * {@code Http} helper for one reason: {@code Http} exposes only string, form and JSON
 * bodies — there is no byte-array publisher, and an image upload needs one.
 *
 * <p>Swallows everything. A webhook that throws into the game thread would turn a
 * missing notification into a crash, which is a strictly worse outcome than the
 * notification simply not arriving.
 */
public final class DiscordTransport {

    /** Long enough for a slow upload, short enough not to pile up. */
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    /** How long to stay quiet after Discord says we are going too fast. */
    private static final long BACKOFF_MS = 30_000L;

    private final HttpClient client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .build();

    private volatile long backoffUntilMs = Long.MIN_VALUE;

    /** Blocking. Call from a worker thread — never from the client tick. */
    public void post(String url, String contentType, byte[] body, long nowMs) {
        if (url == null || url.isBlank() || body == null || body.length == 0) return;
        if (nowMs < backoffUntilMs) {
            SmoleAddon.LOG.debug("SuperMiner webhook: in backoff, dropping a message");
            return;
        }
        try {
            HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(TIMEOUT)
                .header("Content-Type", contentType)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();

            HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
            int code = response.statusCode();
            if (code == 429) {
                backoffUntilMs = nowMs + BACKOFF_MS;
                SmoleAddon.LOG.debug("SuperMiner webhook: rate limited, backing off 30s");
            } else if (code < 200 || code >= 300) {
                SmoleAddon.LOG.debug("SuperMiner webhook: HTTP {}", code);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            SmoleAddon.LOG.debug("SuperMiner webhook: post failed", e);
        }
    }
}
