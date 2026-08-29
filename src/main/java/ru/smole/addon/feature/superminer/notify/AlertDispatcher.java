package ru.smole.addon.feature.superminer.notify;

import java.util.EnumMap;
import java.util.Map;
import java.util.Set;

public final class AlertDispatcher {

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
        boolean inventory = screenshot && cfg.screenshotInventory();

        boolean context = cfg.chatContextLines() > 0 && event.severity().atLeast(Severity.WARN);

        return new Decision(true, mention, screenshot, inventory, context);
    }

    private static boolean wantsFrame(NotifyKind kind, Config cfg) {
        return switch (kind) {
            case STATUS -> cfg.screenshotStatus();
            case SESSION_START, SESSION_END -> false;
            default -> cfg.screenshotAlerts();
        };
    }

    public void reset() {
        lastSent.clear();
    }
}
