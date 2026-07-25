package ru.smole.addon.feature.superminer.failsafe;

import java.util.function.Consumer;

/**
 * Rate-limited dispatch of a webhook body.
 *
 * <p>The transport is injected, so the decision — whether this message may go out at
 * all — is testable while the actual HTTP call stays a one-line lambda at the call
 * site. The limit is not politeness: a flapping detector (a laggy server producing a
 * teleport suspicion every second) would otherwise turn one problem into a few
 * hundred requests, and Discord answers that with a 429 and then silence, exactly
 * when the one message that matters is trying to get through.
 *
 * <p>Pure apart from whatever the injected consumer does; time passed in as
 * {@code nowMs}.
 */
public final class WebhookNotifier {

    private final long minIntervalMs;
    private final Consumer<String> transport;
    private long lastSentMs = Long.MIN_VALUE;

    public WebhookNotifier(long minIntervalMs, Consumer<String> transport) {
        this.minIntervalMs = Math.max(0L, minIntervalMs);
        this.transport = transport;
    }

    /** @return true when the body was handed to the transport. */
    public boolean send(String body, long nowMs) {
        if (body == null || body.isEmpty()) return false;
        if (lastSentMs != Long.MIN_VALUE && nowMs - lastSentMs < minIntervalMs) return false;
        lastSentMs = nowMs;
        transport.accept(body);
        return true;
    }

    /** Forget the rate limit — call when the module is toggled, so a fresh session
     *  is never silenced by the tail of the previous one. */
    public void reset() {
        lastSentMs = Long.MIN_VALUE;
    }
}
