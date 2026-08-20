package ru.smole.addon.protocol.grim;

import org.junit.jupiter.api.Test;
import ru.smole.addon.protocol.DigAction;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for the port itself — does {@link GrimBreakingChecks} agree with the
 * GrimAC source it was copied from?
 *
 * <p>Every case here is a behaviour stated outright in Grim's code or its
 * comments, so a divergence means the port drifted, not that the addon changed.
 * Without this the port is just an assertion generator that happens to agree
 * with whatever the addon does today.
 */
class GrimBreakingChecksTest {

    private static final long A = 1L, B = 2L;

    /** A tool that one-shots stone: {@code getBlockDamage(...) >= 1}. */
    private static GrimBreakingChecks oneShot() {
        return new GrimBreakingChecks(type -> type.hardness() <= 3f ? 1.5 : 0.05);
    }

    /** A tool that needs several ticks on anything. */
    private static GrimBreakingChecks slow() {
        return new GrimBreakingChecks(type -> 0.2);
    }

    // --- the world model in CheckManagerListener.handleDigging --------------

    @Test
    void a_start_on_a_block_the_tool_one_shots_empties_grims_world() {
        GrimBreakingChecks grim = oneShot().with(A, GrimStateType.STONE);

        grim.accept(GrimDig.start(0, A));

        assertEquals(GrimStateType.AIR, grim.blockAt(A),
            "handleDigging writes air on START_DIGGING when getBlockDamage(...) >= 1");
        assertTrue(grim.flags().isEmpty(), "a lone start on a real block is legal");
    }

    @Test
    void a_start_with_a_slow_tool_leaves_the_block_alone() {
        GrimBreakingChecks grim = slow().with(A, GrimStateType.STONE);

        grim.accept(GrimDig.start(0, A));

        assertEquals(GrimStateType.STONE, grim.blockAt(A));
    }

    @Test
    void a_finish_empties_the_world_only_for_breakable_blocks() {
        GrimBreakingChecks grim = slow().with(A, GrimStateType.BEDROCK);

        grim.accept(GrimDig.start(0, A));
        grim.accept(GrimDig.finish(2, A));

        assertEquals(GrimStateType.BEDROCK, grim.blockAt(A),
            "isBreakable() keeps hardness == -1 out of the world update");
    }

    // --- AirLiquidBreak -----------------------------------------------------

    /** The line this whole exercise started from. */
    @Test
    void a_finish_behind_a_one_shot_start_is_the_reported_flag() {
        GrimBreakingChecks grim = oneShot().with(A, GrimStateType.STONE);

        grim.accept(GrimDig.start(0, A));
        grim.accept(GrimDig.finish(0, A));

        assertEquals(List.of("AirLiquidBreak block=air, type=FINISHED_DIGGING"),
            grim.defaultFlags().stream().map(Object::toString).toList());
    }

    @Test
    void a_second_finish_at_a_position_already_reported_broken_flags() {
        GrimBreakingChecks grim = slow().with(A, GrimStateType.STONE);

        grim.accept(GrimDig.start(0, A));
        grim.accept(GrimDig.finish(5, A));
        grim.accept(GrimDig.finish(6, A));

        assertEquals(1, grim.flagsOf("AirLiquidBreak").size());
        assertEquals("block=air, type=FINISHED_DIGGING", grim.flagsOf("AirLiquidBreak").getFirst().detail());
    }

    @Test
    void water_lava_and_the_hitboxless_blocks_all_flag() {
        for (GrimStateType type : List.of(GrimStateType.WATER, GrimStateType.LAVA,
            GrimStateType.BUBBLE_COLUMN, GrimStateType.MOVING_PISTON, GrimStateType.LIGHT)) {
            GrimBreakingChecks grim = slow().with(A, type);

            grim.accept(GrimDig.start(0, A));

            assertEquals(1, grim.flagsOf("AirLiquidBreak").size(), type.name() + " must flag");
        }
    }

    @Test
    void an_unbreakable_block_flags_only_on_the_finish() {
        GrimBreakingChecks starts = slow().with(A, GrimStateType.BEDROCK);
        starts.accept(GrimDig.start(0, A));
        assertTrue(starts.flagsOf("AirLiquidBreak").isEmpty(),
            "you are allowed to start digging bedrock; you just never finish");

        GrimBreakingChecks finishes = slow().with(A, GrimStateType.BEDROCK);
        finishes.accept(GrimDig.start(0, A));
        finishes.accept(GrimDig.finish(2, A));
        assertEquals(1, finishes.flagsOf("AirLiquidBreak").size());
    }

    /**
     * "Fixes false from breaking kelp underwater — the client sends two start
     * digging packets to the server both in the same tick."
     */
    @Test
    void the_second_start_on_water_left_by_a_zero_hardness_block_is_exempt() {
        GrimBreakingChecks grim = oneShot().with(A, GrimStateType.KELP);

        grim.accept(GrimDig.start(7, A));           // breaks the kelp, leaving water
        grim.with(A, GrimStateType.WATER);
        grim.accept(GrimDig.start(7, A));           // same tick, same position

        assertTrue(grim.flags().isEmpty(), "the kelp double-dig patch must hold");
    }

    @Test
    void the_kelp_exemption_does_not_cover_a_later_tick() {
        GrimBreakingChecks grim = oneShot().with(A, GrimStateType.KELP);

        grim.accept(GrimDig.start(7, A));
        grim.with(A, GrimStateType.WATER);
        grim.accept(GrimDig.start(8, A));

        assertEquals(1, grim.flagsOf("AirLiquidBreak").size());
    }

    // --- WrongBreak ---------------------------------------------------------

    @Test
    void a_finish_with_no_start_anywhere_near_it_flags_wrong_break() {
        GrimBreakingChecks grim = slow().with(A, GrimStateType.STONE).with(B, GrimStateType.STONE);

        grim.accept(GrimDig.start(0, A));
        grim.accept(GrimDig.finish(3, B));

        assertEquals(1, grim.flagsOf("WrongBreak").size());
    }

    /**
     * "when a player looks away from the mined block, they send a cancel, and if
     * they look at it again, they don't send another start. (thanks mojang!)"
     */
    @Test
    void a_finish_at_the_last_cancelled_position_is_legal() {
        GrimBreakingChecks grim = slow().with(A, GrimStateType.STONE);

        grim.accept(GrimDig.start(0, A));
        grim.accept(GrimDig.cancel(2, A));
        grim.accept(GrimDig.finish(4, A));

        assertTrue(grim.flagsOf("WrongBreak").isEmpty());
    }

    /**
     * {@code lastBlockWasInstantBreak} short-circuits WrongBreak entirely, so a
     * finish at a position nothing ever started digging rides free — as long as
     * the block is still there. That exemption is exactly why the addon's own
     * stray finishes only ever showed up as AirLiquidBreak: the check that would
     * have named them "a finish for a block you never started" had already stood
     * down.
     */
    @Test
    void a_one_shot_start_excuses_the_finish_that_follows_it_elsewhere() {
        GrimBreakingChecks grim = oneShot().with(A, GrimStateType.STONE).with(B, GrimStateType.STONE);

        grim.accept(GrimDig.start(0, A));
        grim.accept(GrimDig.finish(0, B));

        assertTrue(grim.defaultFlags().isEmpty(),
            "B still holds a block, so only WrongBreak could have fired — and it is exempt");

        grim.accept(GrimDig.finish(1, B));
        assertEquals(List.of("AirLiquidBreak block=air, type=FINISHED_DIGGING"),
            grim.defaultFlags().stream().map(Object::toString).toList(),
            "the repeat is the one that flags: the first finish emptied B");
    }

    // --- InvalidBreak / PositionBreakB --------------------------------------

    @Test
    void a_face_outside_zero_to_five_flags() {
        GrimBreakingChecks grim = slow().with(A, GrimStateType.STONE);

        grim.accept(GrimDig.start(0, A).withFace(255));

        assertEquals(1, grim.flagsOf("InvalidBreak").size());
    }

    @Test
    void a_cancel_with_a_non_down_face_must_be_followed_by_a_start_on_that_face() {
        GrimBreakingChecks bad = slow().with(A, GrimStateType.STONE).with(B, GrimStateType.STONE);
        bad.accept(GrimDig.cancel(0, A).withFace(GrimDig.NORTH));
        bad.accept(GrimDig.start(0, B).withFace(GrimDig.UP));
        assertEquals(1, bad.flagsOf("PositionBreakB").size(),
            "the packet that slipped between the cancel and its start is the flag");

        GrimBreakingChecks good = slow().with(A, GrimStateType.STONE).with(B, GrimStateType.STONE);
        good.accept(GrimDig.cancel(0, A).withFace(GrimDig.NORTH));
        good.accept(GrimDig.start(0, B).withFace(GrimDig.NORTH));
        assertTrue(good.flagsOf("PositionBreakB").isEmpty());
    }

    // --- the experimental split ---------------------------------------------

    @Test
    void experimental_checks_are_reported_separately_because_they_are_off_by_default() {
        GrimBreakingChecks grim = slow().with(A, GrimStateType.STONE).with(B, GrimStateType.STONE);

        grim.accept(GrimDig.start(0, A));
        grim.accept(GrimDig.start(0, B));   // two blocks, one movement tick

        assertEquals(1, grim.flagsOf("MultiBreak").size());
        assertTrue(grim.defaultFlags().isEmpty(),
            "Check.flag() returns early on experimental checks unless the server enables them");
    }

    @Test
    void a_break_with_no_swing_in_the_tick_flags_no_swing_break() {
        GrimBreakingChecks grim = slow().with(A, GrimStateType.STONE);

        grim.acceptAll(List.of(GrimDig.start(0, A).withoutSwing()));

        assertEquals(1, grim.flagsOf("NoSwingBreak").size());
    }

    // --- FastBreak ----------------------------------------------------------

    @Test
    void a_break_every_tick_burns_through_the_delay_balance() {
        GrimBreakingChecks grim = new GrimBreakingChecks(type -> 1.5);
        for (int i = 0; i < 40; i++) grim.with(100 + i, GrimStateType.STONE);

        for (int i = 0; i < 40; i++) {
            grim.accept(new GrimDig(i, DigAction.START, 100 + i, GrimDig.UP, true));
            grim.accept(new GrimDig(i, DigAction.FINISH, 100 + i, GrimDig.UP, true));
        }

        assertFalse(grim.flagsOf("FastBreak").isEmpty(),
            "300ms of credit per break, spent 50ms at a time, runs out inside a second");
    }

    @Test
    void a_break_every_six_ticks_stays_under_the_delay_balance() {
        GrimBreakingChecks grim = new GrimBreakingChecks(type -> 1.5);
        for (int i = 0; i < 40; i++) grim.with(100 + i, GrimStateType.STONE);

        for (int i = 0; i < 40; i++) {
            grim.accept(new GrimDig(i * 6L, DigAction.START, 100 + i, GrimDig.UP, true));
            grim.accept(new GrimDig(i * 6L, DigAction.FINISH, 100 + i, GrimDig.UP, true));
        }

        assertTrue(grim.flagsOf("FastBreak").isEmpty());
    }
}
