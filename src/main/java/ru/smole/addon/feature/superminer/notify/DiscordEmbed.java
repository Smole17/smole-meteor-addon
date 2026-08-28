package ru.smole.addon.feature.superminer.notify;

import java.util.List;
import java.util.Locale;

public final class DiscordEmbed {

    private DiscordEmbed() {}

    private static final int CHAT_FIELD_LIMIT = 1000;

    public static String discord(String botName, String mention, NotifyEvent event,
                                 List<String> chatContext, String footer,
                                 List<String> attachmentNames, String isoTimestamp) {
        StringBuilder sb = new StringBuilder(512);
        sb.append('{');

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
            sb.append("{\"name\":\"Chat\",\"value\":\"")
              .append(escape("```\n" + joinCapped(chatContext) + "\n```"))
              .append("\",\"inline\":false}");
        }
        sb.append(']');
    }

    private static String joinCapped(List<String> lines) {
        StringBuilder sb = new StringBuilder(CHAT_FIELD_LIMIT);
        for (int i = lines.size() - 1; i >= 0; i--) {
            String line = nullToEmpty(lines.get(i));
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
