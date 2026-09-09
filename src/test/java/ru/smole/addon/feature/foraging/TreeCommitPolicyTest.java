package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static ru.smole.addon.feature.foraging.TreeCommitPolicy.Candidate;
import static ru.smole.addon.feature.foraging.TreeCommitPolicy.NONE;

class TreeCommitPolicyTest {

    @Test
    void with_nothing_held_the_nearest_eligible_tree_wins() {
        long chosen = TreeCommitPolicy.choose(NONE, List.of(
            new Candidate(1L, 25.0, true),
            new Candidate(2L, 9.0, true),
            new Candidate(3L, 4.0, false)));

        assertEquals(2L, chosen);
    }

    @Test
    void a_held_tree_is_kept_even_when_a_nearer_one_appears() {
        long chosen = TreeCommitPolicy.choose(1L, List.of(
            new Candidate(1L, 25.0, true),
            new Candidate(2L, 9.0, true)));

        assertEquals(1L, chosen);
    }

    @Test
    void a_held_tree_that_stopped_being_eligible_is_replaced() {
        long chosen = TreeCommitPolicy.choose(1L, List.of(
            new Candidate(1L, 25.0, false),
            new Candidate(2L, 9.0, true)));

        assertEquals(2L, chosen);
    }

    @Test
    void a_held_tree_that_vanished_is_replaced() {
        long chosen = TreeCommitPolicy.choose(1L, List.of(new Candidate(2L, 9.0, true)));

        assertEquals(2L, chosen);
    }

    @Test
    void nothing_eligible_means_nothing_held() {
        assertEquals(NONE, TreeCommitPolicy.choose(1L, List.of(new Candidate(1L, 1.0, false))));
        assertEquals(NONE, TreeCommitPolicy.choose(NONE, List.of()));
    }
}
