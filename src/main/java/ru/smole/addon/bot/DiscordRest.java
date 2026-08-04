package ru.smole.addon.bot;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import ru.smole.addon.SmoleAddon;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Every REST call the bot makes, over the JDK client.
 *
 * <p>Blocking by design — call it from a worker, never from the client tick. Swallows
 * everything: a failed HTTP call must degrade to a missing message, never to an
 * exception crossing into the game.
 *
 * <p>Written against the JDK client rather than Meteor's {@code Http} helper for the
 * same reason the notification transport was: {@code Http} offers no byte-array body
 * publisher, and an image upload needs one.
 */
public final class DiscordRest {

    public static final String API = "https://discord.com/api/v10";

    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    /** Never sleep longer than this on a 429, however long Discord asks for. */
    private static final long MAX_RETRY_SLEEP_MS = 10_000L;

    private final HttpClient client = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .build();

    private final String token;

    public DiscordRest(String token) {
        this.token = token == null ? "" : token.trim();
    }

    public static String channelEndpoint(String channelId) {
        return API + "/channels/" + channelId + "/messages";
    }

    /**
     * The bot's own application id, or null if the token is not accepted.
     *
     * <p>Doubles as the token check: it runs once at connect time, on a worker, and
     * gives the operator a readable failure while they are still at the keyboard.
     */
    public String applicationId() {
        Response response = send("GET", API + "/users/@me", null, null);
        if (response == null || !response.ok()) return null;
        try {
            JsonObject me = JsonParser.parseString(response.body()).getAsJsonObject();
            return me.get("id").getAsString();
        } catch (Exception e) {
            SmoleAddon.LOG.debug("Discord bot: could not read the application id", e);
            return null;
        }
    }

    /** Guild commands appear at once; global ones can take up to an hour. */
    public boolean registerGuildCommands(String appId, String guildId, String commandsJson) {
        // The class promises to swallow everything, and getBytes() below would be
        // evaluated in the caller's frame, outside every try/catch in here.
        if (commandsJson == null || commandsJson.isBlank()) return false;
        Response response = send("PUT",
            API + "/applications/" + appId + "/guilds/" + guildId + "/commands",
            "application/json", commandsJson.getBytes(StandardCharsets.UTF_8));
        return response != null && response.ok();
    }

    public boolean registerGlobalCommands(String appId, String commandsJson) {
        // See registerGuildCommands: the argument is dereferenced before send() can
        // catch anything.
        if (commandsJson == null || commandsJson.isBlank()) return false;
        Response response = send("PUT", API + "/applications/" + appId + "/commands",
            "application/json", commandsJson.getBytes(StandardCharsets.UTF_8));
        return response != null && response.ok();
    }

    /**
     * Type 5 — "the bot is thinking". Discord discards an interaction that is not
     * acknowledged within three seconds, and a hop to the client thread has no bound,
     * so every command is deferred and edited afterwards.
     *
     * <p>Ephemerality is fixed here and cannot be changed by the later edit.
     */
    public void acknowledge(String interactionId, String interactionToken, boolean ephemeral) {
        JsonObject data = new JsonObject();
        if (ephemeral) data.addProperty("flags", 64);

        JsonObject body = new JsonObject();
        body.addProperty("type", 5);
        body.add("data", data);

        send("POST", API + "/interactions/" + interactionId + "/" + interactionToken + "/callback",
            "application/json", body.toString().getBytes(StandardCharsets.UTF_8));
    }

    public void editOriginal(String appId, String interactionToken, String contentType, byte[] body) {
        send("PATCH", API + "/webhooks/" + appId + "/" + interactionToken + "/messages/@original",
            contentType, body);
    }

    public void postToChannel(String channelId, String contentType, byte[] body) {
        send("POST", channelEndpoint(channelId), contentType, body);
    }

    /**
     * Post an already-built body to an already-built URL — what {@link BotTransport} needs.
     *
     * @return null when it landed, otherwise a line fit to show the operator. A channel
     *         post is the one call whose failure the operator must hear about: it is the
     *         entire point of the bot, its two likeliest causes (wrong channel-id, bot
     *         cannot post there) are both things only they can fix, and every symptom of
     *         it — alerts that never arrive, a {@code /shot} that reports success into a
     *         silent channel — looks identical to the feature simply not working.
     */
    public String postTo(String url, String contentType, byte[] body) {
        if (url == null || url.isBlank() || body == null || body.length == 0) {
            // Nothing was attempted, so there is no rejection to report — telling the
            // operator Discord refused a post that was never made sends them auditing
            // permissions over a caller bug. The dispatcher already drops blank-URL
            // messages upstream; this is the belt to that pair of braces.
            SmoleAddon.LOG.debug("Discord bot: postTo called with nothing to send");
            return null;
        }
        Response response = send("POST", url, contentType, body);
        if (response == null) return "the request did not complete — see the log";
        if (response.ok()) return null;
        return describe(response);
    }

    /** Discord's own words where it has any, so the operator can act on them. */
    private static String describe(Response response) {
        String detail = "";
        try {
            JsonObject o = JsonParser.parseString(response.body()).getAsJsonObject();
            if (o.has("message")) detail = o.get("message").getAsString();
        } catch (Exception ignored) {
            // A body we cannot read still leaves the status code, which is the half
            // that names the cause.
        }
        return detail.isBlank()
            ? "HTTP " + response.status()
            : "HTTP " + response.status() + ": " + detail;
    }

    /**
     * Interaction tokens and webhook tokens both live in the path, and a log line is the
     * one place they could escape to. Everything after the id in those two routes is
     * dropped; the endpoint stays identifiable.
     */
    static String redact(String url) {
        if (url == null) return "";
        String marker = "/webhooks/";
        int i = url.indexOf(marker);
        if (i < 0) {
            marker = "/interactions/";
            i = url.indexOf(marker);
        }
        if (i < 0) return url;

        int idEnd = url.indexOf('/', i + marker.length());
        // No second segment means no token in this URL to hide.
        if (idEnd < 0) return url;
        return url.substring(0, idEnd) + "/<token>";
    }

    private record Response(int status, String body) {
        boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    private Response send(String method, String url, String contentType, byte[] body) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                HttpRequest.BodyPublisher publisher = body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofByteArray(body);

                HttpRequest.Builder request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(TIMEOUT)
                    .header("Authorization", "Bot " + token)
                    .header("User-Agent", "DiscordBot (smole-addon, 1.0)")
                    .method(method, publisher);
                if (contentType != null) request.header("Content-Type", contentType);

                HttpResponse<String> response =
                    client.send(request.build(), HttpResponse.BodyHandlers.ofString());

                if (response.statusCode() == 429 && attempt == 0) {
                    sleepAsAsked(response.body());
                    continue;
                }
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    // warn, not debug. A Minecraft client logs at INFO, so a debug line
                    // here is a line that exists nowhere the operator will ever look —
                    // which is how a bot that cannot post to its channel came to look
                    // exactly like a bot that posts nothing at all.
                    SmoleAddon.LOG.warn("Discord bot: {} {} -> HTTP {} {}",
                        method, redact(url), response.statusCode(), response.body());
                }
                return new Response(response.statusCode(), response.body());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            } catch (Exception e) {
                SmoleAddon.LOG.warn("Discord bot: {} {} failed", method, redact(url), e);
                return null;
            }
        }
        return null;
    }

    /** Discord answers a 429 with the seconds to wait; honour it rather than hammering. */
    private static void sleepAsAsked(String body) {
        long millis = 1_000L;
        try {
            JsonObject o = JsonParser.parseString(body).getAsJsonObject();
            if (o.has("retry_after")) {
                millis = (long) (o.get("retry_after").getAsDouble() * 1000.0);
            }
        } catch (Exception ignored) {
            // A 429 without a readable body still deserves the default pause.
        }
        try {
            Thread.sleep(Math.max(100L, Math.min(MAX_RETRY_SLEEP_MS, millis)));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
