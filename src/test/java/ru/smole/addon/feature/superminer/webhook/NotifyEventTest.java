package ru.smole.addon.feature.superminer.webhook;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The vocabulary every other class in the package is phrased in. */
class NotifyEventTest {

    @Test
    void severity_is_ordered_so_the_mention_threshold_means_something() {
        assertTrue(Severity.CRITICAL.atLeast(Severity.WARN));
        assertTrue(Severity.WARN.atLeast(Severity.WARN));
        assertFalse(Severity.INFO.atLeast(Severity.WARN));
    }

    @Test
    void the_events_that_must_never_be_suppressed_have_no_rate_limit() {
        // A kick or a death is the one message the operator is waiting for. A
        // window on either would mean the second of two disconnects goes unseen.
        assertEquals(0L, NotifyKind.DISCONNECT.minIntervalMs());
        assertEquals(0L, NotifyKind.DEATH.minIntervalMs());
    }

    @Test
    void an_alarm_kind_outranks_a_routine_one_by_default() {
        assertEquals(Severity.CRITICAL, NotifyKind.DISCONNECT.defaultSeverity());
        assertEquals(Severity.INFO, NotifyKind.STATUS.defaultSeverity());
    }

    @Test
    void every_kind_has_a_usable_label() {
        for (NotifyKind k : NotifyKind.values()) {
            assertNotNull(k.label(), k.name());
            assertFalse(k.label().isBlank(), k.name());
            assertTrue(k.minIntervalMs() >= 0L, k.name());
        }
    }

    @Test
    void the_factory_takes_the_kinds_default_severity_and_wants_a_frame() {
        NotifyEvent e = NotifyEvent.of(NotifyKind.STUCK, "Stuck", "no blocks for 5 min");
        assertEquals(NotifyKind.STUCK, e.kind());
        assertEquals(Severity.WARN, e.severity());
        assertTrue(e.wantsScreenshot());
        assertEquals(List.of(), e.fields());
    }

    @Test
    void withers_copy_rather_than_mutate() {
        NotifyEvent base = NotifyEvent.of(NotifyKind.FAILSAFE, "t", "d");
        NotifyEvent raised = base.withSeverity(Severity.CRITICAL);
        assertNotSame(base, raised);
        assertEquals(Severity.WARN, base.severity());
        assertEquals(Severity.CRITICAL, raised.severity());
        assertTrue(base.withoutScreenshot().wantsScreenshot() == false);
        assertTrue(base.wantsScreenshot());
    }

    @Test
    void fields_are_defensively_copied_so_a_caller_cannot_mutate_a_sent_event() {
        List<NotifyEvent.Field> mutable = new ArrayList<>();
        mutable.add(new NotifyEvent.Field("a", "1", true));
        NotifyEvent e = NotifyEvent.of(NotifyKind.STATUS, "t", "d").withFields(mutable);
        mutable.clear();
        assertEquals(1, e.fields().size());
        assertThrows(UnsupportedOperationException.class,
            () -> e.fields().add(new NotifyEvent.Field("b", "2", false)));
    }

    @Test
    void nulls_collapse_to_empty_rather_than_blowing_up_later_in_the_json() {
        NotifyEvent e = new NotifyEvent(NotifyKind.STATUS, Severity.INFO, null, null, null, true);
        assertEquals("", e.title());
        assertEquals("", e.description());
        assertEquals(List.of(), e.fields());
    }
}
