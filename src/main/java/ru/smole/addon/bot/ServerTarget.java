package ru.smole.addon.bot;

import java.util.Optional;

/**
 * A server address an operator typed, once it has been established that it is one.
 *
 * <p>Minecraft has its own parser, and it is the wrong tool here: {@code
 * ServerAddress.parse} answers anything it cannot read with a private INVALID instance —
 * host {@code server.invalid}, port 25565 — instead of throwing. Hand it a typo and the
 * client dials a name that resolves to nothing, so the operator learns about it as a
 * connection timeout half a minute later rather than as "that is not an address".
 *
 * <p>No Minecraft import belongs in this file. That is what lets the grammar below be
 * a unit test rather than something discovered in-game.
 */
public record ServerTarget(String host, int port) {

    /** Minecraft's default port. An address that omits one means this. */
    public static final int DEFAULT_PORT = 25565;

    /** The DNS ceiling on the whole host. Longer than this is not a name anyone can resolve. */
    private static final int MAX_HOST_LENGTH = 253;

    /**
     * The DNS ceiling on a single dot-separated label. {@code IDN.toASCII} throws over
     * this, {@code ServerAddress.getAddress()} catches that and returns {@code ""}, and
     * {@code InetAddress.getByName("")} resolves to loopback — so an over-long label is
     * not a cosmetic rejection, it is the difference between "no such server" and "dial
     * the local machine".
     */
    private static final int MAX_LABEL_LENGTH = 63;

    private static final int MAX_PORT = 65535;

    /** @return the target, or empty if {@code raw} is not an address. */
    public static Optional<ServerTarget> parse(String raw) {
        if (raw == null) return Optional.empty();
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return Optional.empty();

        // At most one colon. This is also what excludes IPv6, bare (::1) and bracketed
        // ([::1]:25565) alike: the flat rule is only defensible because IPv6 is out of
        // scope, so the two decisions stand or fall together.
        int colon = trimmed.indexOf(':');
        if (colon != trimmed.lastIndexOf(':')) return Optional.empty();

        String host = colon < 0 ? trimmed : trimmed.substring(0, colon);
        if (!validHost(host)) return Optional.empty();

        int port = DEFAULT_PORT;
        if (colon >= 0) {
            port = parsePort(trimmed.substring(colon + 1));
            if (port < 0) return Optional.empty();
        }
        return Optional.of(new ServerTarget(host, port));
    }

    /**
     * The canonical string: the bare host unless a non-default port was asked for.
     *
     * <p>An explicit {@code :25565} therefore collapses. The two forms are identical in
     * effect, and collapsing them leaves one string to show the operator and to hand to
     * {@code ServerAddress.parse}.
     */
    public String address() {
        return port == DEFAULT_PORT ? host : host + ":" + port;
    }

    /** @return the port, or -1 if {@code text} is not one. */
    private static int parsePort(String text) {
        // The length guard is what keeps the accumulator below from overflowing.
        if (text.isEmpty() || text.length() > 5) return -1;

        int value = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') return -1;
            value = value * 10 + (c - '0');
        }
        return value >= 1 && value <= MAX_PORT ? value : -1;
    }

    private static boolean validHost(String host) {
        if (host.isEmpty() || host.length() > MAX_HOST_LENGTH) return false;

        // DNS rules apply per label, not to the whole host, so the loop tracks the
        // length of the label currently being scanned and checks it at every dot. A
        // leading dot, a trailing dot, and "a..b" all fall out of this for free: each
        // produces a label of length zero, which validLabel already rejects.
        int labelLength = 0;
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            boolean allowed = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9') || c == '.' || c == '-' || c == '_';
            if (!allowed) return false;

            if (c == '.') {
                if (!validLabel(host, i - labelLength, i)) return false;
                labelLength = 0;
            } else {
                labelLength++;
            }
        }
        // The final label never sees a closing dot, so it needs its own check.
        if (!validLabel(host, host.length() - labelLength, host.length())) return false;

        // A dotted quad passes these rules unchanged, so IPv4 needs no branch of its own.
        return true;
    }

    /** A DNS label: 1 to 63 characters, and no leading or trailing dash. */
    private static boolean validLabel(String host, int start, int end) {
        int length = end - start;
        if (length == 0 || length > MAX_LABEL_LENGTH) return false;
        return host.charAt(start) != '-' && host.charAt(end - 1) != '-';
    }
}
