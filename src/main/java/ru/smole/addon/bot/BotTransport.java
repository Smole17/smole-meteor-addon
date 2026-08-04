package ru.smole.addon.bot;

import ru.smole.addon.feature.superminer.notify.AlertNotifier;

import java.util.function.Consumer;

/**
 * Delivers notification bodies as the bot.
 *
 * <p>The whole of the webhook replacement. {@link AlertNotifier} already hands a URL to
 * an injected transport, so nothing in the notification package had to learn that the
 * destination is now a channel and the request now carries an Authorization header.
 *
 * <p>It does add one thing the webhook never had: somewhere for a rejection to go. The
 * notification package has no way to report a failed send — {@code post} returns void,
 * by design, because an alert that cannot be delivered must not throw into the game
 * thread that raised it. That leaves this class as the only point where "Discord refused
 * it" is still a fact anyone holds, so it is the point that hands it to the operator.
 */
public final class BotTransport implements AlertNotifier.Transport {

    private final DiscordRest rest;
    private final Consumer<String> onFailure;

    /**
     * @param onFailure given a line describing the rejection, on the calling worker
     *                  thread. Must not throw and must not assume the client thread.
     */
    public BotTransport(DiscordRest rest, Consumer<String> onFailure) {
        this.rest = rest;
        this.onFailure = onFailure;
    }

    @Override
    public void post(String url, String contentType, byte[] body, long nowMs) {
        String failure = rest.postTo(url, contentType, body);
        if (failure == null || onFailure == null) return;
        try {
            onFailure.accept(failure);
        } catch (Throwable ignored) {
            // Reporting a failure must never become a second failure. The line is
            // already in the log by the time we get here.
        }
    }
}
