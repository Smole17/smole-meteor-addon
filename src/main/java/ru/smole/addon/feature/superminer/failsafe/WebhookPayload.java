package ru.smole.addon.feature.superminer.failsafe;

/**
 * Builds the Discord-webhook JSON body. Kept separate from the sending so the part
 * that can be wrong — field assembly and string escaping — is unit-testable without
 * a network.
 *
 * <p>Hand-rolled rather than pulled from a JSON library because the shape is fixed
 * and the alternative is dragging a dependency into a class that must never fail at
 * an awkward moment. Escaping follows RFC 8259: the two mandatory escapes, the five
 * shorthand control escapes, and {@code \}{@code u00XX} for everything else below
 * 0x20.
 */
public final class WebhookPayload {

    private WebhookPayload() {}

    /** Discord's red, for the embed stripe. */
    private static final int COLOR = 0xE74C3C;

    /**
     * @param botName   the name the message is posted under
     * @param mention   pinged before the embed; null or blank for no ping
     * @param title     embed title, e.g. the failsafe label
     * @param detail    embed body
     * @return a JSON object body ready to POST
     */
    public static String discord(String botName, String mention, String title, String detail) {
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"username\":\"").append(escape(nullToEmpty(botName))).append('"');
        if (mention != null && !mention.isBlank()) {
            sb.append(",\"content\":\"").append(escape(mention)).append('"');
        }
        sb.append(",\"embeds\":[{\"title\":\"").append(escape(nullToEmpty(title)))
          .append("\",\"description\":\"").append(escape(nullToEmpty(detail)))
          .append("\",\"color\":").append(COLOR).append("}]}");
        return sb.toString();
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    static String escape(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"'  -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) sb.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        return sb.toString();
    }
}
