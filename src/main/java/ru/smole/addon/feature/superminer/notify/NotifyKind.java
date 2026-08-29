package ru.smole.addon.feature.superminer.notify;

public enum NotifyKind {

    FAILSAFE      ("Failsafe tripped",   Severity.WARN,      60_000L),
    CHAT_MENTION  ("Mentioned in chat",  Severity.WARN,      30_000L),
    DISCONNECT    ("Disconnected",       Severity.CRITICAL,       0L),
    DEATH         ("Died",               Severity.CRITICAL,       0L),
    LOW_HEALTH    ("Low health",         Severity.WARN,      60_000L),
    STUCK         ("Not mining",         Severity.WARN,     300_000L),
    SESSION_START ("Session started",    Severity.INFO,           0L),
    SESSION_END   ("Session ended",      Severity.INFO,           0L),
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

    public long minIntervalMs() {
        return minIntervalMs;
    }
}
