package ru.smole.addon.bot;

import ru.smole.addon.feature.superminer.notify.AlertNotifier;

/**
 * Delivers notification bodies as the bot.
 *
 * <p>The whole of the webhook replacement. {@link AlertNotifier} already hands a URL to
 * an injected transport, so nothing in the notification package had to learn that the
 * destination is now a channel and the request now carries an Authorization header.
 */
public final class BotTransport implements AlertNotifier.Transport {

    private final DiscordRest rest;

    public BotTransport(DiscordRest rest) {
        this.rest = rest;
    }

    @Override
    public void post(String url, String contentType, byte[] body, long nowMs) {
        rest.postTo(url, contentType, body);
    }
}
