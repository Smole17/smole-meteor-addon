package ru.smole.addon.bot;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The Discord gateway, as a function from an incoming frame to a list of things to do.
 *
 * <p>Every judgement lives here and nowhere else: {@link DiscordGateway} owns a socket
 * and a scheduler, and does only what this class returns. That split is the point —
 * IDENTIFY versus RESUME, zombie detection, which close codes are worth retrying, are
 * exactly the parts that are hard to get right and impossible to test through a real
 * socket, and here they are ordinary method calls on ordinary strings.
 *
 * <p>Not thread-safe. It is driven from the socket callback and from the heartbeat
 * task; {@link DiscordGateway} is what confines those to one place.
 */
public final class GatewayProtocol {

    /**
     * Close codes Discord will refuse for the same reason on every retry. Reconnecting
     * on these is not resilience, it is a hot loop against someone else's rate limiter.
     */
    private static final Set<Integer> FATAL_CLOSE_CODES = Set.of(4004, 4010, 4011, 4012, 4013, 4014);

    /** Fallback if HELLO somehow arrives without one; Discord's usual value. */
    private static final long DEFAULT_HEARTBEAT_MS = 41_250L;

    /** Something for the runner to do. */
    public sealed interface Action {
        /** Write this text frame to the socket. */
        record Send(String json) implements Action {}
        /** Start beating at this interval, replacing any existing schedule. */
        record ScheduleHeartbeat(long intervalMs) implements Action {}
        /** Drop the socket and reopen against {@link GatewayProtocol#resumeUrl()}. */
        record ReconnectResume() implements Action {}
        /** Drop the socket and reopen against the main gateway URL. */
        record ReconnectFresh() implements Action {}
        /** Stop. Do not reconnect. Tell the operator why. */
        record FatalStop(String reason) implements Action {}
        record Ready(String sessionId, String resumeUrl, List<String> guildIds) implements Action {}
        /** The {@code d} object of an INTERACTION_CREATE, verbatim. */
        record Interaction(String json) implements Action {}
    }

    private final String token;

    private String sessionId;
    private String resumeUrl;
    private Integer lastSequence;
    private boolean awaitingAck;

    public GatewayProtocol(String token) {
        this.token = token == null ? "" : token;
    }

    public List<Action> onMessage(String raw) {
        JsonObject msg = parseObject(raw);
        if (msg == null || !msg.has("op") || !msg.get("op").isJsonPrimitive()) return List.of();

        int op;
        try {
            op = msg.get("op").getAsInt();
        } catch (Exception e) {
            return List.of();
        }

        if (msg.has("s") && msg.get("s").isJsonPrimitive()) {
            try {
                lastSequence = msg.get("s").getAsInt();
            } catch (Exception ignored) {
                // A non-numeric sequence is not worth dropping the connection over.
            }
        }

        return switch (op) {
            case 0 -> onDispatch(msg);
            case 1 -> List.of(new Action.Send(heartbeatFrame()));
            case 7 -> List.of(new Action.ReconnectResume());
            case 9 -> onInvalidSession(msg);
            case 10 -> onHello(msg);
            case 11 -> {
                awaitingAck = false;
                yield List.of();
            }
            default -> List.of();
        };
    }

    /**
     * The heartbeat is due. If the previous one was never acknowledged the connection
     * is open but dead — Discord's own guidance — and the only cure is a new socket.
     * Which socket depends on whether there is a session to resume, exactly as it does
     * in {@link #onClose}: a connection that zombied before the first READY has nothing
     * to resume onto, so it must come back as a fresh IDENTIFY.
     */
    public List<Action> onHeartbeatDue() {
        if (awaitingAck) {
            awaitingAck = false;
            return List.of(sessionId != null
                ? new Action.ReconnectResume()
                : new Action.ReconnectFresh());
        }
        awaitingAck = true;
        return List.of(new Action.Send(heartbeatFrame()));
    }

    public List<Action> onClose(int code, String reason) {
        if (FATAL_CLOSE_CODES.contains(code)) {
            String tail = reason == null || reason.isBlank() ? "" : " — " + reason;
            return List.of(new Action.FatalStop("Discord closed the gateway with " + code + tail));
        }
        awaitingAck = false;
        return List.of(sessionId != null ? new Action.ReconnectResume() : new Action.ReconnectFresh());
    }

    public void reset() {
        sessionId = null;
        resumeUrl = null;
        lastSequence = null;
        awaitingAck = false;
    }

    public String sessionId() {
        return sessionId;
    }

    public String resumeUrl() {
        return resumeUrl;
    }

    public Integer lastSequence() {
        return lastSequence;
    }

    public boolean awaitingAck() {
        return awaitingAck;
    }

    private List<Action> onDispatch(JsonObject msg) {
        String type = string(msg, "t");
        JsonObject d = object(msg, "d");
        if (d == null) return List.of();

        if ("READY".equals(type)) {
            sessionId = emptyToNull(string(d, "session_id"));
            resumeUrl = emptyToNull(string(d, "resume_gateway_url"));
            List<String> guilds = new ArrayList<>();
            if (d.has("guilds") && d.get("guilds").isJsonArray()) {
                for (JsonElement g : d.getAsJsonArray("guilds")) {
                    if (!g.isJsonObject()) continue;
                    String id = string(g.getAsJsonObject(), "id");
                    if (!id.isEmpty()) guilds.add(id);
                }
            }
            return List.of(new Action.Ready(sessionId, resumeUrl, List.copyOf(guilds)));
        }

        if ("INTERACTION_CREATE".equals(type)) {
            return List.of(new Action.Interaction(d.toString()));
        }

        return List.of();
    }

    private List<Action> onInvalidSession(JsonObject msg) {
        boolean resumable = msg.has("d")
            && msg.get("d").isJsonPrimitive()
            && msg.get("d").getAsJsonPrimitive().isBoolean()
            && msg.get("d").getAsBoolean();

        if (resumable && sessionId != null) return List.of(new Action.ReconnectResume());

        sessionId = null;
        resumeUrl = null;
        lastSequence = null;
        return List.of(new Action.ReconnectFresh());
    }

    private List<Action> onHello(JsonObject msg) {
        long interval = DEFAULT_HEARTBEAT_MS;
        JsonObject d = object(msg, "d");
        if (d != null && d.has("heartbeat_interval") && d.get("heartbeat_interval").isJsonPrimitive()) {
            try {
                long parsed = d.get("heartbeat_interval").getAsLong();
                if (parsed > 0L) interval = parsed;
            } catch (Exception ignored) {
                // keep the default
            }
        }
        awaitingAck = false;
        return List.of(
            new Action.ScheduleHeartbeat(interval),
            new Action.Send(sessionId != null ? resumeFrame() : identifyFrame()));
    }

    private String identifyFrame() {
        JsonObject properties = new JsonObject();
        properties.addProperty("os", "java");
        properties.addProperty("browser", "smole-addon");
        properties.addProperty("device", "smole-addon");

        JsonObject d = new JsonObject();
        d.addProperty("token", token);
        // We subscribe to no gateway events. Interactions are delivered regardless of
        // intents, so this is what lets the app avoid the privileged MESSAGE_CONTENT
        // toggle entirely.
        d.addProperty("intents", 0);
        d.add("properties", properties);

        return frame(2, d);
    }

    private String resumeFrame() {
        JsonObject d = new JsonObject();
        d.addProperty("token", token);
        d.addProperty("session_id", sessionId);
        d.addProperty("seq", lastSequence == null ? 0 : lastSequence);
        return frame(6, d);
    }

    private String heartbeatFrame() {
        JsonObject o = new JsonObject();
        o.addProperty("op", 1);
        if (lastSequence == null) o.add("d", JsonNull.INSTANCE);
        else o.addProperty("d", lastSequence);
        return o.toString();
    }

    private static String frame(int op, JsonObject d) {
        JsonObject o = new JsonObject();
        o.addProperty("op", op);
        o.add("d", d);
        return o.toString();
    }

    private static JsonObject parseObject(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            JsonElement parsed = JsonParser.parseString(raw);
            return parsed.isJsonObject() ? parsed.getAsJsonObject() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static JsonObject object(JsonObject parent, String key) {
        return parent.has(key) && parent.get(key).isJsonObject() ? parent.getAsJsonObject(key) : null;
    }

    private static String string(JsonObject parent, String key) {
        if (!parent.has(key) || !parent.get(key).isJsonPrimitive()) return "";
        try {
            return parent.get(key).getAsString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() ? null : s;
    }
}
