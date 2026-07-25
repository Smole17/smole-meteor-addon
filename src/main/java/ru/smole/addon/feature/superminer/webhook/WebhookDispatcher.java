package ru.smole.addon.feature.superminer.webhook;

import java.util.EnumMap;
import java.util.Map;
import java.util.Set;

/**
 * Decides whether a {@link NotifyEvent} goes out, whether it pings, and what rides
 * along with it. Nothing else in the package makes a judgement — the transport posts
 * what it is handed, and the payload builder formats what it is given.
 *
 * <p>Pure apart from the per-kind timestamps it remembers; time arrives as
 * {@code nowMs}. That is what makes the one property worth guaranteeing testable:
 * <b>a low-value message can never silence a high-value one.</b> The implementation
 * this replaces held a single shared limit, so a status heartbeat sent shortly before
 * a kick suppressed the kick — the rate limit defeating its own purpose at the only
 * moment anyone cared.
 */
public final class WebhookDispatcher {

    /** Everything the decision needs from the module's settings, resolved per post. */
    public record Config(
        String url,
        String mention,
        Severity mentionFrom,
        Set<NotifyKind> enabled,
        boolean screenshotStatus,
        boolean screenshotAlerts,
        boolean screenshotInventory,
        int chatContextLines
    ) {}

    /** The verdict. {@code mention} is "" when this one should arrive quietly. */
    public record Decision(
        boolean send,
        String mention,
        boolean withScreenshot,
        boolean withInventory,
        boolean withChatContext
    ) {
        public static final Decision DROP = new Decision(false, "", false, false, false);
    }

    private final Map<NotifyKind, Long> lastSent = new EnumMap<>(NotifyKind.class);

    public Decision decide(NotifyEvent event, Config cfg, long nowMs) {
        if (event == null || cfg == null) return Decision.DROP;
        if (cfg.url() == null || cfg.url().isBlank()) return Decision.DROP;

        NotifyKind kind = event.kind();
        if (cfg.enabled() == null || !cfg.enabled().contains(kind)) return Decision.DROP;

        // The window is only consulted, never advanced, by a suppressed event: a
        // detector firing every tick would otherwise hold its own gate shut forever.
        long window = kind.minIntervalMs();
        if (window > 0L) {
            Long last = lastSent.get(kind);
            if (last != null && nowMs - last < window) return Decision.DROP;
        }
        lastSent.put(kind, nowMs);

        boolean mentionable = cfg.mention() != null && !cfg.mention().isBlank()
            && cfg.mentionFrom() != null && event.severity().atLeast(cfg.mentionFrom());
        String mention = mentionable ? cfg.mention() : "";

        boolean screenshot = event.wantsScreenshot() && wantsFrame(kind, cfg);
        // An inventory frame without a game frame is a picture of a menu with no
        // context, and it costs the same GUI open. Gate it behind the game frame.
        boolean inventory = screenshot && cfg.screenshotInventory();

        boolean context = cfg.chatContextLines() > 0 && event.severity().atLeast(Severity.WARN);

        return new Decision(true, mention, screenshot, inventory, context);
    }

    private static boolean wantsFrame(NotifyKind kind, Config cfg) {
        return switch (kind) {
            case STATUS -> cfg.screenshotStatus();
            // Fired on toggle, when there is nothing yet worth looking at.
            case SESSION_START, SESSION_END -> false;
            default -> cfg.screenshotAlerts();
        };
    }

    /** Forget every window — call on module toggle, so a fresh session is never
     *  silenced by the tail of the previous one. */
    public void reset() {
        lastSent.clear();
    }
}
