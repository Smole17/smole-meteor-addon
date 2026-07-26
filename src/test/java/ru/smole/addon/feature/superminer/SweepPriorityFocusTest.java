package ru.smole.addon.feature.superminer;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

class SweepPriorityFocusTest {

    private static SweepAimController.Candidate c(long id, int priority, int breakTicks) {
        return new SweepAimController.Candidate(id, 0f, 0f, 0f, breakTicks, priority);
    }

    // --- tier selection ---

    @Test
    void tier_emptyOrAllRejected_isZero() {
        assertEquals(0, SweepPriorityFocus.tier(List.of(), x -> true));
        assertEquals(0, SweepPriorityFocus.tier(List.of(c(1, 5, 1)), x -> false));
    }

    @Test
    void tier_takesTheHighestAdmitted() {
        assertEquals(3, SweepPriorityFocus.tier(List.of(c(1, 0, 1), c(2, 3, 1), c(3, 1, 1)), x -> true));
    }

    /** The tier must come from the FILTERED set — a high-priority block outside the
     *  sweep cone must not raise the tier and starve every in-cone candidate. */
    @Test
    void tier_ignoresRejectedCandidates() {
        assertEquals(1, SweepPriorityFocus.tier(List.of(c(1, 1, 1), c(2, 5, 1)), x -> x.id() == 1L));
    }

    @Test
    void tier_allOrdinary_isZero() {
        assertEquals(0, SweepPriorityFocus.tier(List.of(c(1, 0, 1), c(2, 0, 1)), x -> true));
    }

    // --- focus hold ---

    @Test
    void noLatch_holdsNothing() {
        SweepPriorityFocus focus = new SweepPriorityFocus();
        assertNull(focus.hold(List.of(c(1, 3, 5))));
        assertEquals(SweepPriorityFocus.NO_TARGET, focus.latchedId());
    }

    @Test
    void ordinaryBlock_isNeverLatched() {
        SweepPriorityFocus focus = new SweepPriorityFocus();
        focus.latch(c(1, 0, 5));
        assertEquals(SweepPriorityFocus.NO_TARGET, focus.latchedId());
        assertNull(focus.hold(List.of(c(1, 0, 5))));
    }

    @Test
    void nullPick_isNeverLatched() {
        SweepPriorityFocus focus = new SweepPriorityFocus();
        focus.latch(null);
        assertEquals(SweepPriorityFocus.NO_TARGET, focus.latchedId());
    }

    /** The core requirement: a slow priority block keeps the aim tick after tick
     *  instead of being crossed and left standing. */
    @Test
    void slowPriorityBlock_isHeldUntilItBreaks() {
        SweepPriorityFocus focus = new SweepPriorityFocus();
        SweepAimController.Candidate ore = c(1, 5, 12);
        List<SweepAimController.Candidate> candidates = List.of(ore, c(2, 0, 1));

        focus.latch(ore);
        assertEquals(1L, focus.latchedId());
        for (int tick = 0; tick < 12; tick++) {
            assertSame(ore, focus.hold(candidates), "must still hold at tick " + tick);
        }
    }

    /** Block gone from the candidate set == broken (or excluded upstream): release. */
    @Test
    void latchReleases_whenTheBlockLeavesTheCandidateSet() {
        SweepPriorityFocus focus = new SweepPriorityFocus();
        SweepAimController.Candidate ore = c(1, 5, 12);
        focus.latch(ore);
        assertSame(ore, focus.hold(List.of(ore)));

        assertNull(focus.hold(List.of(c(2, 0, 1))));
        assertEquals(SweepPriorityFocus.NO_TARGET, focus.latchedId());
    }

    /** Belt-and-braces: a block that never leaves the candidate set must not freeze
     *  the sweep forever. */
    @Test
    void latchExpires_afterSlackPlusBreakTicks() {
        SweepPriorityFocus focus = new SweepPriorityFocus();
        SweepAimController.Candidate stubborn = c(1, 5, 4);
        List<SweepAimController.Candidate> candidates = List.of(stubborn);

        focus.latch(stubborn);
        int budget = SweepPriorityFocus.HOLD_SLACK_TICKS + 4;
        for (int tick = 0; tick < budget; tick++) {
            assertSame(stubborn, focus.hold(candidates), "must hold through tick " + tick);
        }
        assertNull(focus.hold(candidates), "must give up once the budget is spent");
        assertEquals(SweepPriorityFocus.NO_TARGET, focus.latchedId());
    }

    /** After giving up, the cooldown must stop an immediate re-latch of the same
     *  block — otherwise the budget restarts every tick and the freeze is permanent. */
    @Test
    void cooldown_blocksRelatchAfterGivingUp() {
        SweepPriorityFocus focus = new SweepPriorityFocus();
        SweepAimController.Candidate stubborn = c(1, 5, 1);
        List<SweepAimController.Candidate> candidates = List.of(stubborn);

        focus.latch(stubborn);
        // Expiry needs HOLD_SLACK_TICKS + breakTicks + 1 total hold() calls (see
        // latchExpires_afterSlackPlusBreakTicks: the budget-th call still holds,
        // only the NEXT one gives up) — so the loop bound must include breakTicks,
        // not just HOLD_SLACK_TICKS.
        for (int tick = 0; tick <= SweepPriorityFocus.HOLD_SLACK_TICKS + stubborn.breakTicks(); tick++) {
            focus.hold(candidates);
        }
        assertEquals(SweepPriorityFocus.NO_TARGET, focus.latchedId(), "budget should be spent");

        focus.latch(stubborn);
        assertEquals(SweepPriorityFocus.NO_TARGET, focus.latchedId(), "cooldown must refuse this");

        for (int tick = 0; tick < SweepPriorityFocus.COOLDOWN_TICKS; tick++) {
            focus.hold(candidates);
        }
        focus.latch(stubborn);
        assertEquals(1L, focus.latchedId(), "latching must work again once cooled down");
    }

    @Test
    void reset_clearsTheLatchAndTheCooldown() {
        SweepPriorityFocus focus = new SweepPriorityFocus();
        focus.latch(c(1, 5, 5));
        focus.reset();
        assertEquals(SweepPriorityFocus.NO_TARGET, focus.latchedId());

        focus.latch(c(2, 5, 5));
        assertEquals(2L, focus.latchedId(), "reset must not leave a cooldown behind");
    }

    @Test
    void aimTakenElsewhere_doesNotSpendTheHoldBudget() {
        SweepPriorityFocus focus = new SweepPriorityFocus();
        SweepAimController.Candidate ore = c(1, 5, 1);
        List<SweepAimController.Candidate> candidates = List.of(ore);

        focus.latch(ore);
        // Far more ticks than the budget, but every one of them is a tick where
        // something else (front-drill) owned the aim.
        for (int tick = 0; tick < (SweepPriorityFocus.HOLD_SLACK_TICKS + 1) * 3; tick++) {
            assertNull(focus.hold(candidates, true));
        }
        assertEquals(1L, focus.latchedId(), "latch must survive ticks it never got the aim on");
        assertSame(ore, focus.hold(candidates, false), "and resume once the aim is free");
    }

    @Test
    void singleArgHold_behavesAsAimNotTaken() {
        SweepPriorityFocus focus = new SweepPriorityFocus();
        SweepAimController.Candidate ore = c(1, 5, 1);
        focus.latch(ore);
        assertSame(ore, focus.hold(List.of(ore)));
    }
}
