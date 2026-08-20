package ru.smole.addon.protocol;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static ru.smole.addon.protocol.BreakPacketGuard.Verdict.*;

class BreakPacketGuardTest {

    private static final long A = 1L, B = 2L;

    private final BreakPacketGuard guard = new BreakPacketGuard();

    // --- what must never be dropped ----------------------------------------

    /**
     * {@code AirLiquidBreak} returns before its first branch on a cancel, and the
     * server needs it to stop digging. Dropping one leaves the server thinking a
     * dig is still in flight.
     */
    @Test
    void a_cancel_is_always_sent_whatever_is_at_the_position() {
        assertEquals(ALLOW, guard.inspect(0, DigAction.CANCEL, A, DigBlock.AIR, false));
        assertEquals(ALLOW, guard.inspect(0, DigAction.CANCEL, A, DigBlock.ofLiquid(), false));
        assertEquals(ALLOW, guard.inspect(0, DigAction.CANCEL, A, DigBlock.ofUnbreakable(), false));
    }

    @Test
    void an_ordinary_slow_break_passes_untouched() {
        assertEquals(ALLOW, guard.inspect(0, DigAction.START, A, DigBlock.SOLID, true));
        // the prediction destroyed the block before the finish reached the wire
        assertEquals(ALLOW, guard.inspect(5, DigAction.FINISH, A, DigBlock.AIR, true));
    }

    @Test
    void an_instant_break_start_passes_even_though_the_position_is_already_empty() {
        assertEquals(ALLOW, guard.inspect(0, DigAction.START, A, DigBlock.AIR, true),
            "startDestroyBlock destroys inside the prediction and sends the start after");
    }

    /** A start on bedrock is legal — you just never get to finish it. */
    @Test
    void a_start_on_an_unbreakable_block_is_allowed_and_its_finish_is_not() {
        assertEquals(ALLOW, guard.inspect(0, DigAction.START, A, DigBlock.ofUnbreakable(), true));
        assertEquals(DROP_UNBREAKABLE, guard.inspect(5, DigAction.FINISH, A, DigBlock.ofUnbreakable(), true));
    }

    // --- what must be dropped ----------------------------------------------

    @Test
    void nothing_is_ever_dug_out_of_water_or_lava() {
        assertEquals(DROP_LIQUID, guard.inspect(0, DigAction.START, A, DigBlock.ofLiquid(), true));
        assertEquals(DROP_LIQUID, guard.inspect(0, DigAction.FINISH, A, DigBlock.ofLiquid(), true));
    }

    @Test
    void the_hitboxless_blocks_go_the_same_way() {
        assertEquals(DROP_NO_HITBOX, guard.inspect(0, DigAction.START, A, DigBlock.ofNoHitbox(), true));
        assertEquals(DROP_NO_HITBOX, guard.inspect(0, DigAction.FINISH, A, DigBlock.ofNoHitbox(), true));
    }

    /**
     * A raw send at an empty position — SuperNuker with {@code include-air}, or
     * SmoleInstaMine still firing at a block that is long gone. Air outside a
     * prediction cannot be the client's own break, because the client's own break
     * is what opens the prediction.
     */
    @Test
    void a_packet_aimed_at_air_outside_a_prediction_is_dropped() {
        assertEquals(DROP_AIR, guard.inspect(0, DigAction.START, A, DigBlock.AIR, false));
        assertEquals(DROP_AIR, guard.inspect(0, DigAction.FINISH, A, DigBlock.AIR, false));
    }

    /** The BetterMine/SpeedMine shape: start and finish on a one-shot block. */
    @Test
    void a_finish_behind_an_instant_start_at_the_same_position_is_dropped() {
        assertEquals(ALLOW, guard.inspect(3, DigAction.START, A, DigBlock.AIR, true));
        assertEquals(DROP_INSTANT_FINISH, guard.inspect(3, DigAction.FINISH, A, DigBlock.AIR, true));
    }

    @Test
    void and_stays_dropped_on_later_ticks_because_the_position_is_still_empty() {
        guard.inspect(3, DigAction.START, A, DigBlock.AIR, true);

        assertEquals(DROP_INSTANT_FINISH, guard.inspect(9, DigAction.FINISH, A, DigBlock.AIR, true));
    }

    /**
     * The old BetterMine burst: a start and a finish for a neighbour in one tick,
     * with the client's own world untouched at that position — the mixin only set
     * the breaking animation there, never the block. No vanilla path can produce
     * a same-tick pair at all, so the block state does not enter into it.
     */
    @Test
    void a_finish_in_the_same_tick_as_its_start_is_dropped_even_on_a_solid_block() {
        assertEquals(ALLOW, guard.inspect(3, DigAction.START, A, DigBlock.SOLID, true));

        assertEquals(DROP_SAME_TICK_FINISH, guard.inspect(3, DigAction.FINISH, A, DigBlock.SOLID, true));
    }

    @Test
    void the_next_tick_is_far_enough_apart_to_be_a_real_break() {
        assertEquals(ALLOW, guard.inspect(3, DigAction.START, A, DigBlock.SOLID, true));

        assertEquals(ALLOW, guard.inspect(4, DigAction.FINISH, A, DigBlock.AIR, true));
    }

    @Test
    void a_second_finish_at_a_position_this_client_already_broke_is_dropped() {
        guard.inspect(0, DigAction.START, A, DigBlock.SOLID, true);
        assertEquals(ALLOW, guard.inspect(5, DigAction.FINISH, A, DigBlock.AIR, true));

        assertEquals(DROP_ALREADY_BROKEN, guard.inspect(6, DigAction.FINISH, A, DigBlock.AIR, true));
        assertEquals(DROP_ALREADY_BROKEN, guard.inspect(7, DigAction.FINISH, A, DigBlock.SOLID, true),
            "the client's own world lags the server's; the memory does not");
    }

    @Test
    void the_memory_is_per_position() {
        guard.inspect(0, DigAction.START, A, DigBlock.SOLID, true);
        guard.inspect(5, DigAction.FINISH, A, DigBlock.AIR, true);

        assertEquals(ALLOW, guard.inspect(6, DigAction.START, B, DigBlock.SOLID, true));
        assertEquals(ALLOW, guard.inspect(9, DigAction.FINISH, B, DigBlock.AIR, true));
    }

    // --- the piercing weapon clause -----------------------------------------

    /**
     * A spear in hand plus an autoclicker in a mob fight is a steady stream of
     * flags for blocks nobody was mining: on 1.21.11+ clients Grim rejects every
     * dig packet sent while one is held, whatever the block is.
     */
    @Test
    void a_piercing_weapon_in_hand_makes_every_dig_illegal() {
        guard.holdingPiercingWeapon(true);

        assertEquals(DROP_PIERCING_WEAPON, guard.inspect(0, DigAction.START, A, DigBlock.SOLID, true));
        assertEquals(DROP_PIERCING_WEAPON, guard.inspect(0, DigAction.FINISH, A, DigBlock.SOLID, true));
        assertEquals(ALLOW, guard.inspect(0, DigAction.CANCEL, A, DigBlock.SOLID, true),
            "the cancel still has to reach the server");
    }

    @Test
    void and_putting_it_away_restores_ordinary_mining() {
        guard.holdingPiercingWeapon(true);
        guard.inspect(0, DigAction.START, A, DigBlock.SOLID, true);

        guard.holdingPiercingWeapon(false);

        assertEquals(ALLOW, guard.inspect(1, DigAction.START, A, DigBlock.SOLID, true));
    }

    // --- resync -------------------------------------------------------------

    /** A refilling mine, a rejected break, a piston: the position is live again. */
    @Test
    void a_block_reappearing_clears_the_memory_of_having_broken_it() {
        guard.inspect(0, DigAction.START, A, DigBlock.SOLID, true);
        guard.inspect(5, DigAction.FINISH, A, DigBlock.AIR, true);

        guard.observeBlockUpdate(A, false);

        assertEquals(ALLOW, guard.inspect(20, DigAction.FINISH, A, DigBlock.AIR, true));
    }

    /**
     * The client posts a block update for every position its own prediction
     * empties. Treating that as confirmation would erase the memory one tick
     * after taking it.
     */
    @Test
    void an_update_to_air_confirms_nothing_and_clears_nothing() {
        guard.inspect(0, DigAction.START, A, DigBlock.SOLID, true);
        guard.inspect(5, DigAction.FINISH, A, DigBlock.AIR, true);

        guard.observeBlockUpdate(A, true);

        assertEquals(DROP_ALREADY_BROKEN, guard.inspect(6, DigAction.FINISH, A, DigBlock.AIR, true));
    }

    @Test
    void the_memory_expires_so_a_position_can_never_be_vetoed_for_a_whole_session() {
        guard.inspect(0, DigAction.START, A, DigBlock.SOLID, true);
        guard.inspect(1, DigAction.FINISH, A, DigBlock.AIR, true);

        long later = 1 + BreakPacketGuard.MEMORY_TICKS + 1;
        assertEquals(ALLOW, guard.inspect(later, DigAction.FINISH, A, DigBlock.AIR, true));
    }

    @Test
    void a_world_change_forgets_every_position() {
        guard.inspect(0, DigAction.START, A, DigBlock.SOLID, true);
        guard.inspect(1, DigAction.FINISH, A, DigBlock.AIR, true);
        assertEquals(1, guard.remembered());

        guard.reset();

        assertEquals(0, guard.remembered());
        assertEquals(ALLOW, guard.inspect(2, DigAction.FINISH, A, DigBlock.AIR, true));
    }

    /** A tick counter that went backwards means a new world; nothing carries over. */
    @Test
    void a_rewound_tick_counter_drops_stale_memory_rather_than_trusting_it() {
        guard.inspect(500, DigAction.START, A, DigBlock.SOLID, true);
        guard.inspect(500, DigAction.FINISH, A, DigBlock.AIR, true);

        assertEquals(ALLOW, guard.inspect(3, DigAction.FINISH, A, DigBlock.AIR, true));
    }
}
