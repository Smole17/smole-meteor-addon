package ru.smole.addon.bot;

/**
 * What to put in the edited interaction response.
 *
 * <p>The content is capped at 1900 characters. Discord refuses a message body over
 * 2000 with an HTTP 400, and a refused reply leaves the interaction stuck on
 * "thinking" forever — a truncated answer is strictly better than no answer.
 *
 * <p>There is deliberately no ephemerality flag here. Discord fixes that at the
 * acknowledgement, before this record exists, and the edit that carries this content
 * cannot change it afterwards — so a flag on the reply could only ever be a field that
 * looks like it decides something and does not. Every reply is ephemeral; see
 * {@code SmoleBot.handleInteraction}.
 */
public record CommandReply(String content) {

    private static final int LIMIT = 1900;

    public CommandReply {
        content = content == null || content.isBlank() ? "Done." : content;
        if (content.length() > LIMIT) content = content.substring(0, LIMIT) + "…";
    }

    public static CommandReply text(String content) {
        return new CommandReply(content);
    }
}
