package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Whether this tick may break the committed target by NAMING it, instead of waiting for the
 * crosshair to arrive on it.
 *
 * <p><b>Why the question exists.</b> Vanilla breaks {@code mc.hitResult} and nothing else
 * ({@code Minecraft.continueAttack}), so throughput is capped by crosshair ARRIVALS, not by
 * anything about breaking. Measured over 238 seconds of a Sweep session: 0.393 breaks per
 * MINING tick against a ceiling of 1.000, and the missing 0.607 is entirely the aperture —
 * 22.0% of ticks inside vanilla's post-break window, 10.5% with the crosshair on air, 6.8%
 * on a block outside the mine set, 3.6% on floor the brakes are sparing, and 17.9% with the
 * head still in flight. {@code MultiPlayerGameMode.startDestroyBlock} reads none of that and
 * — critically — never reads {@code destroyDelay}, so one call a tick on a fresh position is
 * one block a tick.
 *
 * <p><b>Why it is not simply "always yes".</b> Four of the answers below are refusals that
 * cost throughput on purpose, and each is a packet shape rather than a preference:
 *
 * <ul>
 *   <li><b>A block the tool does not one-shot.</b> {@code startDestroyBlock} sets
 *       {@code isDestroying}/{@code destroyBlockPos} and returns without breaking anything.
 *       The vanilla key driver owns that state, and the next tick's crosshair move aborts
 *       it — a start/abort churn that never lands a block. Grinding stays vanilla's.</li>
 *   <li><b>A grind already in flight.</b> {@code startDestroyBlock} on a different position
 *       opens with {@code ABORT_DESTROY_BLOCK} at {@code destroyBlockPos}, discarding every
 *       tick already paid into it.</li>
 *   <li><b>A tick vanilla will break on anyway.</b> Two breaks in one tick is what Grim's
 *       {@code MultiBreak} keys on, and the second buys nothing: 1 per tick already IS 20
 *       BPS.</li>
 *   <li><b>The vanilla attack latch.</b> A screen is open or {@code attackCooldown} is
 *       pending — states in which no client breaks a block at all.</li>
 * </ul>
 *
 * <p>Pure so it can be unit-tested without Minecraft classes; the caller supplies the
 * vanilla facts through {@code IMultiPlayerGameModeAccessor}.
 */
class PositionBreakPolicyTest {

    private static final long TARGET = 4242L;

    /** Everything permitting: a wanted, reachable, one-shot target and a quiet vanilla. */
    private static PositionBreakPolicy.Facts clear() {
        return new PositionBreakPolicy.Facts(
            TARGET, true, true, true, false, false, false, false, false, false, false, true);
    }

    @Test
    void a_target_outside_the_aim_cone_is_not_named() {
        // The complaint from the seat: blocks coming off to the side of where the head is
        // pointing. The break waits for the glide; the glide is never bent onto the break.
        assertEquals(PositionBreakPolicy.NO_POS,
            PositionBreakPolicy.breakAt(clear().withWithinAimCone(false)));
    }

    @Test
    void the_aim_cone_is_not_answerable_by_multi_break() {
        assertEquals(PositionBreakPolicy.NO_POS,
            PositionBreakPolicy.breakAt(clear().withWithinAimCone(false).withMultiBreak(true)));
    }

    @Test
    void names_the_committed_target() {
        assertEquals(TARGET, PositionBreakPolicy.breakAt(clear()));
    }

    @Test
    void no_committed_target_breaks_nothing() {
        assertEquals(PositionBreakPolicy.NO_POS,
            PositionBreakPolicy.breakAt(clear().withTargetId(PositionBreakPolicy.NO_POS)));
    }

    @Test
    void a_paused_miner_breaks_nothing() {
        // pause-mining-while-moving is the operator's instruction, not an optimisation to
        // trade away. See BreakDelayPolicy for the same refusal on the key path.
        assertEquals(PositionBreakPolicy.NO_POS,
            PositionBreakPolicy.breakAt(clear().withBreakPaused(true)));
    }

    @Test
    void the_vanilla_attack_latch_stops_it() {
        assertEquals(PositionBreakPolicy.NO_POS,
            PositionBreakPolicy.breakAt(clear().withAttackLatched(true)));
    }

    @Test
    void a_target_outside_the_mine_set_is_never_named() {
        // The whole point of naming the block instead of sweeping onto it: a block we refuse
        // simply never appears in a packet. On the key path this was 6.8% of ticks spent
        // holding the key up over protected geometry.
        assertEquals(PositionBreakPolicy.NO_POS,
            PositionBreakPolicy.breakAt(clear().withTargetWanted(false)));
    }

    @Test
    void a_target_out_of_reach_is_never_named() {
        assertEquals(PositionBreakPolicy.NO_POS,
            PositionBreakPolicy.breakAt(clear().withTargetInReach(false)));
    }

    @Test
    void a_block_the_tool_does_not_one_shot_is_left_to_vanilla() {
        assertEquals(PositionBreakPolicy.NO_POS,
            PositionBreakPolicy.breakAt(clear().withTargetOneShot(false)));
    }

    @Test
    void a_grind_in_flight_is_never_interrupted() {
        assertEquals(PositionBreakPolicy.NO_POS,
            PositionBreakPolicy.breakAt(clear().withGrindInFlight(true)));
    }

    @Test
    void the_tick_vanilla_will_break_on_is_left_alone() {
        assertEquals(PositionBreakPolicy.NO_POS,
            PositionBreakPolicy.breakAt(clear().withVanillaBreaksThisTick(true)));
    }

    @Test
    void the_post_break_window_does_not_stop_it() {
        // The 22.0% of MINING ticks that read `dly` are vanilla's destroyDelay counting
        // down inside continueDestroyBlock. startDestroyBlock never reads that field, so
        // these ticks are the single largest block of throughput this policy recovers —
        // and there is deliberately no `cooling` input for it to refuse on.
        assertEquals(TARGET, PositionBreakPolicy.breakAt(clear()));
    }

    @Test
    void a_refusal_anywhere_is_enough() {
        // No input rescues another. Order between them is unobservable by construction:
        // every one of them alone yields NO_POS, so the policy cannot be made to depend on
        // which was checked first.
        assertEquals(PositionBreakPolicy.NO_POS, PositionBreakPolicy.breakAt(
            clear().withBreakPaused(true).withTargetOneShot(false).withGrindInFlight(true)));
        assertEquals(PositionBreakPolicy.NO_POS, PositionBreakPolicy.breakAt(
            clear().withTargetWanted(false).withVanillaBreaksThisTick(true)));
    }

    @Test
    void a_named_break_stands_off_inside_grims_fast_break_gap() {
        // startDestroyBlock never reads destroyDelay, so nothing else stops this driver from
        // putting a START one tick after a grind finished. Grim's FastBreak is armed in a
        // stock install and has no decay term below 275 ms, so those STARTs accumulate: the
        // ported check flags on the sixth. See FastBreakCooldownPolicy.
        assertEquals(PositionBreakPolicy.NO_POS,
            PositionBreakPolicy.breakAt(clear().withGrindCooling(true)));
    }

    @Test
    void the_gap_is_the_only_thing_that_term_withholds() {
        // It must not leak into the ordinary case: one-shot breaks emit no FINISHED_DIGGING,
        // so FastBreak never sees them and naming them a tick apart stays free.
        assertEquals(TARGET, PositionBreakPolicy.breakAt(clear().withGrindCooling(false)));
    }

    // --- sharing a tick with vanilla ----------------------------------------

    /**
     * The mutual exclusion is what {@code v} in the census counts, and it was the largest
     * refusal by far: 1091 of 1604 mining ticks over a measured session. Vanilla takes at
     * most one block a tick, so those are ticks with a second block available and nothing
     * spending it. {@code multi-break} is the operator saying to spend it.
     */
    @Test
    void multi_break_lets_the_named_break_share_a_tick_with_vanilla() {
        PositionBreakPolicy.Facts f = clear()
            .withVanillaBreaksThisTick(true)
            .withMultiBreak(true);
        assertEquals(TARGET, PositionBreakPolicy.breakAt(f));
    }

    @Test
    void without_the_setting_it_still_stands_down() {
        PositionBreakPolicy.Facts f = clear()
            .withVanillaBreaksThisTick(true)
            .withMultiBreak(false);
        assertEquals(PositionBreakPolicy.NO_POS, PositionBreakPolicy.breakAt(f));
    }

    /**
     * The one refusal {@code multi-break} may never override. Naming the block vanilla is
     * about to take means a START for a position Grim has already emptied in its world copy,
     * which is {@code AirLiquidBreak} — armed in a stock install, and the alert that started
     * this whole line of work.
     */
    @Test
    void the_block_vanilla_is_taking_is_refused_however_the_setting_stands() {
        for (boolean multi : new boolean[]{false, true}) {
            PositionBreakPolicy.Facts f = clear()
                .withVanillaBreaksThisTick(true)
                .withSameAsVanillaTarget(true)
                .withMultiBreak(multi);
            assertEquals(PositionBreakPolicy.NO_POS, PositionBreakPolicy.breakAt(f),
                "multi-break=" + multi);
        }
    }

    /** Every other refusal survives the setting; it buys one term, not a bypass. */
    @Test
    void multi_break_overrides_nothing_else() {
        PositionBreakPolicy.Facts on = clear().withMultiBreak(true);
        assertEquals(PositionBreakPolicy.NO_POS,
            PositionBreakPolicy.breakAt(on.withTargetOneShot(false)));
        assertEquals(PositionBreakPolicy.NO_POS,
            PositionBreakPolicy.breakAt(on.withGrindInFlight(true)));
        assertEquals(PositionBreakPolicy.NO_POS,
            PositionBreakPolicy.breakAt(on.withGrindCooling(true)));
        assertEquals(PositionBreakPolicy.NO_POS,
            PositionBreakPolicy.breakAt(on.withAttackLatched(true)));
        assertEquals(PositionBreakPolicy.NO_POS,
            PositionBreakPolicy.breakAt(on.withTargetWanted(false)));
    }
}
