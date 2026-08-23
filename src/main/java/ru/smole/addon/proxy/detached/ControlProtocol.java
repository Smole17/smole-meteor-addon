package ru.smole.addon.proxy.detached;

import java.util.Locale;
import java.util.Optional;
import ru.smole.addon.proxy.ClientId;
import ru.smole.addon.proxy.ProxyState;

/**
 * The whole vocabulary the module and its detached proxy share. Kept as plain lines rather
 * than a serialisation library because both ends ship in the same jar and the alphabet is
 * four commands and four events — a format a person can read out of a log is worth more here
 * than one a framework can extend.
 */
final class ControlProtocol {

    enum Command {
        STATUS, SWAP, STOP, QUIT;
    }

    record Event(Kind kind, ClientId client, String reason) {
        enum Kind {
            JOINED, LEFT, CONTROL, ENDED;
        }

        /**
         * Constructs an event, normalizing fields based on kind. ENDED events store the reason
         * and always use PRIMARY client (the proxy process may not know which game client originated
         * the close). JOINED, LEFT, and CONTROL events store which client performed the action;
         * reason is always empty (those events don't carry explanatory text over the wire).
         */
        Event {
            if (kind == Kind.ENDED) {
                client = ClientId.PRIMARY;
            } else {
                reason = "";
            }
        }
    }

    static final String OK = "ok";
    static final String ERR = "err";

    private ControlProtocol() {
    }

    static Optional<Command> parseCommand(String line) {
        String trimmed = line == null ? "" : line.trim().toUpperCase(Locale.ROOT);
        for (Command command : Command.values()) {
            if (command.name().equals(trimmed)) return Optional.of(command);
        }
        return Optional.empty();
    }

    static String formatStatus(ProxyState state) {
        return "ok status listening=" + state.listening()
            + " primary=" + state.primaryOnline()
            + " secondary=" + state.secondaryOnline()
            + " active=" + state.active().name()
            + " nickname=" + state.nickname()
            + " server=" + state.serverAddress()
            + " startedAt=" + state.startedAtMillis();
    }

    /** @return empty when the line is not a status answer this build understands */
    static Optional<ProxyState> parseStatus(String line) {
        if (line == null || !line.startsWith("ok status ")) return Optional.empty();

        try {
            String[] fields = line.substring("ok status ".length()).split(" ", 7);
            if (fields.length != 7) return Optional.empty();

            boolean listening = Boolean.parseBoolean(value(fields[0]));
            ProxyState state = listening ? ProxyState.listening(value(fields[5])) : ProxyState.OFF;
            return Optional.of(state
                .withClient(ClientId.PRIMARY, Boolean.parseBoolean(value(fields[1])))
                .withClient(ClientId.SECONDARY, Boolean.parseBoolean(value(fields[2])))
                .withActive(ClientId.valueOf(value(fields[3])))
                .withSession(value(fields[4]), Long.parseLong(value(fields[6]))));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    static String formatEvent(Event event) {
        return "event " + event.kind().name().toLowerCase(Locale.ROOT) + " "
            + (event.kind() == Event.Kind.ENDED ? event.reason() : event.client().name());
    }

    static Optional<Event> parseEvent(String line) {
        if (line == null || !line.startsWith("event ")) return Optional.empty();

        String[] parts = line.substring("event ".length()).split(" ", 2);
        if (parts.length != 2) return Optional.empty();

        try {
            Event.Kind kind = Event.Kind.valueOf(parts[0].toUpperCase(Locale.ROOT));
            return Optional.of(kind == Event.Kind.ENDED
                ? new Event(kind, ClientId.PRIMARY, parts[1])
                : new Event(kind, ClientId.valueOf(parts[1]), ""));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /** {@code key=value} with an empty value allowed, which is what an unnamed session looks like. */
    private static String value(String field) {
        int equals = field.indexOf('=');
        if (equals < 0) throw new IllegalArgumentException("not a field: " + field);
        return field.substring(equals + 1);
    }
}
