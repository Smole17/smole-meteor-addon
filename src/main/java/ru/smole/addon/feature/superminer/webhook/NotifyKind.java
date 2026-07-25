package ru.smole.addon.feature.superminer.webhook;

/**
 * What happened, and how often we are willing to say so.
 *
 * <p>The minimum interval is <em>per kind</em>, which is the whole point. A single
 * shared limit — what the pre-existing webhook had — means a heartbeat sent shortly
 * before a kick suppresses the kick, inverting the purpose of the rate limit at the
 * exact moment it matters. A window of {@code 0} means "never suppress": for a
 * disconnect or a death, the second occurrence is as important as the first.
 */
public enum NotifyKind {

    FAILSAFE      ("Failsafe tripped",   Severity.WARN,      60_000L),
    CHAT_MENTION  ("Mentioned in chat",  Severity.WARN,      30_000L),
    DISCONNECT    ("Disconnected",       Severity.CRITICAL,       0L),
    DEATH         ("Died",               Severity.CRITICAL,       0L),
    LOW_HEALTH    ("Low health",         Severity.WARN,      60_000L),
    STUCK         ("Not mining",         Severity.WARN,     300_000L),
    SESSION_START ("Session started",    Severity.INFO,           0L),
    SESSION_END   ("Session ended",      Severity.INFO,           0L),
    /** Paced by the module's own interval setting, so it needs no window of its own. */
    STATUS        ("Status",             Severity.INFO,           0L);

    private final String label;
    private final Severity defaultSeverity;
    private final long minIntervalMs;

    NotifyKind(String label, Severity defaultSeverity, long minIntervalMs) {
        this.label = label;
        this.defaultSeverity = defaultSeverity;
        this.minIntervalMs = minIntervalMs;
    }

    public String label() {
        return label;
    }

    public Severity defaultSeverity() {
        return defaultSeverity;
    }

    /** 0 means the kind is never rate-limited. */
    public long minIntervalMs() {
        return minIntervalMs;
    }
}
