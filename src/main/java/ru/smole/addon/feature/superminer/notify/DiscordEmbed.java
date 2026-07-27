package ru.smole.addon.feature.superminer.notify;

import java.util.List;
import java.util.Locale;

/**
 * Builds the Discord message JSON body. Kept separate from the sending so the part
 * that can be wrong — field assembly and string escaping — is unit-testable without
 * a network.
 *
 * <p>Hand-rolled rather than pulled from a JSON library because the shape is fixed
 * and the alternative is dragging a dependency into a class that must never fail at
 * an awkward moment. Escaping follows RFC 8259: the two mandatory escapes, the five
 * shorthand control escapes, and {@code \}{@code u00XX} for everything else below
 * 0x20.
 *
 * <p>When images are attached the body becomes the {@code payload_json} part of a
 * multipart request — see {@link MultipartBody}. Discord embeds hold one image, so
 * the first attachment is referenced by the embed and any further ones render
 * beneath it as ordinary attachments.
 */
public final class DiscordEmbed {

    private DiscordEmbed() {}

    /** How many chat lines can be inlined before Discord's 1024-char field cap bites. */
    private static final int CHAT_FIELD_LIMIT = 1000;

    /**
     * @param botName         the name the message is posted under; null or blank omits
     *                        the {@code username} field entirely, which is what every
     *                        caller wants — only a webhook could override the display
     *                        name, and a bot posts as itself
     * @param mention         pinged before the embed; null or blank for no ping
     * @param event           what happened
     * @param chatContext     recent chat lines, oldest first; empty for none
     * @param footer          small print under the embed, e.g. server and player
     * @param attachmentNames file names in the same order as the multipart parts
     * @param isoTimestamp    RFC 3339 timestamp for the embed
     * @return a JSON object body
     */
    public static String discord(String botName, String mention, NotifyEvent event,
                                 List<String> chatContext, String footer,
                                 List<String> attachmentNames, String isoTimestamp) {
        StringBuilder sb = new StringBuilder(512);
        sb.append('{');

        // Only a webhook could override the display name. A bot posts as itself, so an
        // empty username is a field that says nothing in every single payload.
        if (botName != null && !botName.isBlank()) {
            sb.append("\"username\":\"").append(escape(botName)).append("\",");
        }

        if (mention != null && !mention.isBlank()) {
            sb.append("\"content\":\"").append(escape(mention)).append("\",");
        }

        sb.append("\"embeds\":[{\"title\":\"").append(escape(event.title()))
          .append("\",\"description\":\"").append(escape(event.description()))
          .append("\",\"color\":").append(event.severity().color());

        if (isoTimestamp != null && !isoTimestamp.isBlank()) {
            sb.append(",\"timestamp\":\"").append(escape(isoTimestamp)).append('"');
        }

        appendFields(sb, event.fields(), chatContext);

        if (footer != null && !footer.isBlank()) {
            sb.append(",\"footer\":{\"text\":\"").append(escape(footer)).append("\"}");
        }

        if (attachmentNames != null && !attachmentNames.isEmpty()) {
            sb.append(",\"image\":{\"url\":\"attachment://")
              .append(escape(attachmentNames.get(0))).append("\"}");
        }

        sb.append("}]");

        if (attachmentNames != null && !attachmentNames.isEmpty()) {
            sb.append(",\"attachments\":[");
            for (int i = 0; i < attachmentNames.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append("{\"id\":").append(i).append(",\"filename\":\"")
                  .append(escape(attachmentNames.get(i))).append("\"}");
            }
            sb.append(']');
        }

        return sb.append('}').toString();
    }

    private static void appendFields(StringBuilder sb, List<NotifyEvent.Field> fields,
                                     List<String> chatContext) {
        boolean hasChat = chatContext != null && !chatContext.isEmpty();
        if (fields.isEmpty() && !hasChat) return;

        sb.append(",\"fields\":[");
        boolean first = true;
        for (NotifyEvent.Field f : fields) {
            if (!first) sb.append(',');
            first = false;
            sb.append("{\"name\":\"").append(escape(f.name()))
              .append("\",\"value\":\"").append(escape(f.value()))
              .append("\",\"inline\":").append(f.inline()).append('}');
        }
        if (hasChat) {
            if (!first) sb.append(',');
            // Fenced so server colour codes and stray markdown cannot reflow the
            // message into something unreadable on a phone.
            sb.append("{\"name\":\"Chat\",\"value\":\"")
              .append(escape("```\n" + joinCapped(chatContext) + "\n```"))
              .append("\",\"inline\":false}");
        }
        sb.append(']');
    }

    /** Keeps the newest lines when the block would overrun Discord's field cap. */
    private static String joinCapped(List<String> lines) {
        StringBuilder sb = new StringBuilder(CHAT_FIELD_LIMIT);
        for (int i = lines.size() - 1; i >= 0; i--) {
            String line = nullToEmpty(lines.get(i));
            // A separator is only ever written between two lines, so the very first
            // (newest) line into an empty builder costs nothing extra — charging it
            // for one anyway would drop a line that fits exactly at the cap.
            int sepLen = sb.length() == 0 ? 0 : 1;
            if (sb.length() + line.length() + sepLen > CHAT_FIELD_LIMIT) break;
            sb.insert(0, sb.length() == 0 ? line : line + "\n");
        }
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
                    if (c < 0x20) sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else sb.append(c);
                }
            }
        }
        return sb.toString();
    }
}
