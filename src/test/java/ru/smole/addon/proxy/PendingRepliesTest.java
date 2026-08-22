package ru.smole.addon.proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import ru.smole.addon.proxy.PendingReplies.Kind;
import ru.smole.addon.proxy.PendingReplies.Reply;

class PendingRepliesTest {

    @Test
    void an_untracked_id_is_relayed_when_the_active_client_answers() {
        PendingReplies replies = new PendingReplies();

        assertTrue(replies.onAnswer(Kind.PING, 7L, ClientId.PRIMARY, true));
        assertFalse(replies.onAnswer(Kind.PING, 7L, ClientId.SECONDARY, false));
    }

    @Test
    void only_the_first_answer_from_the_active_client_travels() {
        PendingReplies replies = new PendingReplies();
        replies.track(Kind.PING, 7L);

        assertTrue(replies.onAnswer(Kind.PING, 7L, ClientId.PRIMARY, true));
        assertFalse(replies.onAnswer(Kind.PING, 7L, ClientId.PRIMARY, true));
    }

    @Test
    void an_inactive_answer_is_held_back() {
        PendingReplies replies = new PendingReplies();
        replies.track(Kind.KEEP_ALIVE, 99L);

        assertFalse(replies.onAnswer(Kind.KEEP_ALIVE, 99L, ClientId.SECONDARY, false));
        assertEquals(1, replies.size(), "the answer is remembered for a possible handover");
    }

    @Test
    void an_entry_both_clients_settled_is_dropped() {
        PendingReplies replies = new PendingReplies();
        replies.track(Kind.PING, 1L);

        replies.onAnswer(Kind.PING, 1L, ClientId.PRIMARY, true);
        replies.onAnswer(Kind.PING, 1L, ClientId.SECONDARY, false);

        assertEquals(0, replies.size());
    }

    @Test
    void handover_takes_the_answers_the_new_active_client_already_gave() {
        PendingReplies replies = new PendingReplies();
        replies.track(Kind.PING, 1L);
        replies.track(Kind.KEEP_ALIVE, 2L);
        replies.track(Kind.PING, 3L);

        replies.onAnswer(Kind.PING, 1L, ClientId.SECONDARY, false);
        replies.onAnswer(Kind.KEEP_ALIVE, 2L, ClientId.SECONDARY, false);

        List<Reply> flushed = replies.takeUnrelayedAnswersOf(ClientId.SECONDARY);
        assertEquals(List.of(new Reply(Kind.PING, 1L), new Reply(Kind.KEEP_ALIVE, 2L)), flushed);
        assertTrue(replies.takeUnrelayedAnswersOf(ClientId.SECONDARY).isEmpty(), "flushed answers are not resent");
        assertEquals(1, replies.size(), "the id nobody answered stays outstanding");
    }

    @Test
    void a_ping_and_a_keep_alive_with_the_same_number_are_separate() {
        PendingReplies replies = new PendingReplies();
        replies.track(Kind.PING, 5L);
        replies.track(Kind.KEEP_ALIVE, 5L);

        replies.onAnswer(Kind.PING, 5L, ClientId.SECONDARY, false);

        assertEquals(List.of(new Reply(Kind.PING, 5L)), replies.takeUnrelayedAnswersOf(ClientId.SECONDARY));
    }

    @Test
    void tracking_is_bounded() {
        PendingReplies replies = new PendingReplies();
        for (int i = 0; i < 500; i++) replies.track(Kind.PING, i);

        assertEquals(64, replies.size());
        assertFalse(replies.onAnswer(Kind.PING, 0L, ClientId.SECONDARY, false),
            "the oldest ids were dropped, so their answers are treated as untracked");
    }

    @Test
    void forgetting_a_departed_client_clears_what_it_settled() {
        PendingReplies replies = new PendingReplies();
        replies.track(Kind.PING, 1L);
        replies.onAnswer(Kind.PING, 1L, ClientId.PRIMARY, true);

        replies.forget(ClientId.SECONDARY);

        assertEquals(0, replies.size());
    }

    @Test
    void forgetting_the_relayer_does_not_cause_duplicate_relay() {
        PendingReplies replies = new PendingReplies();
        replies.track(Kind.KEEP_ALIVE, 99L);

        assertTrue(replies.onAnswer(Kind.KEEP_ALIVE, 99L, ClientId.PRIMARY, true), "PRIMARY's answer is relayed");
        replies.forget(ClientId.PRIMARY);

        assertFalse(replies.onAnswer(Kind.KEEP_ALIVE, 99L, ClientId.SECONDARY, true),
            "SECONDARY's answer must not relay after PRIMARY departed");
    }

    @Test
    void eager_cleanup_still_works_after_a_disconnect() {
        PendingReplies replies = new PendingReplies();
        replies.track(Kind.PING, 1L);

        assertFalse(replies.onAnswer(Kind.PING, 1L, ClientId.SECONDARY, false), "SECONDARY's answer is held back");
        replies.forget(ClientId.PRIMARY);

        List<Reply> flushed = replies.takeUnrelayedAnswersOf(ClientId.SECONDARY);
        assertEquals(List.of(new Reply(Kind.PING, 1L)), flushed, "held-back answer is still flushed after disconnect");
    }
}
