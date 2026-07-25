package ru.smole.addon.feature.superminer.webhook;

import java.util.List;

/**
 * One thing worth telling the operator about, in a form that carries no opinion on
 * how — or whether — it gets delivered. That decision belongs to
 * {@link WebhookDispatcher}; the producer's job is only to state what happened.
 *
 * <p>Immutable, with nulls collapsed at construction. A null slipping through to the
 * JSON builder would produce a body Discord silently drops, and a silently dropped
 * alert is worse than a malformed one — nothing tells you it happened.
 */
public record NotifyEvent(
    NotifyKind kind,
    Severity severity,
    String title,
    String description,
    List<Field> fields,
    boolean wantsScreenshot
) {

    /** One name/value row in the embed. */
    public record Field(String name, String value, boolean inline) {
        public Field {
            name = name == null ? "" : name;
            value = value == null ? "" : value;
        }
    }

    public NotifyEvent {
        title = title == null ? "" : title;
        description = description == null ? "" : description;
        fields = fields == null ? List.of() : List.copyOf(fields);
    }

    /** The usual entry point: the kind's default severity, and a frame is welcome. */
    public static NotifyEvent of(NotifyKind kind, String title, String description) {
        return new NotifyEvent(kind, kind.defaultSeverity(), title, description, List.of(), true);
    }

    public NotifyEvent withSeverity(Severity severity) {
        return new NotifyEvent(kind, severity, title, description, fields, wantsScreenshot);
    }

    public NotifyEvent withFields(List<Field> fields) {
        return new NotifyEvent(kind, severity, title, description, fields, wantsScreenshot);
    }

    public NotifyEvent withoutScreenshot() {
        return new NotifyEvent(kind, severity, title, description, fields, false);
    }
}
