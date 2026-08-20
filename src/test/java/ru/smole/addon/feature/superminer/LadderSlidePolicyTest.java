package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A ladder underfoot is not a stance — it is a slide.
 *
 * <h2>The false premise</h2>
 *
 * <p>{@code TargetSelector} carried this, twice, verbatim:
 *
 * <blockquote>Water and ladders are not "mid-air": <b>the player holds position</b> and mines
 * fine there.</blockquote>
 *
 * <p>Half of it is right. Water does hold you. A ladder does not: vanilla's {@code LivingEntity}
 * clamps vertical motion to <b>-0.15 per tick</b> while {@code onClimbable} — verified in the
 * 26.2 bytecode, next to {@code isSuppressingSlidingDownLadder}, which is the sneak that zeroes
 * it. Press nothing and you sink at 0.15 * 20 = <b>3.0 blocks a second</b>.
 *
 * <h2>What it cost</h2>
 *
 * <p>Measured 2026-08-19 at 20:48:27, six consecutive windows:
 *
 * <pre>
 *   dY  -2.0 -3.0 -3.0 -2.9 -2.9 -2.9     ~17 blocks down
 *   bps  2.0  1.9  1.0  2.0  2.0  2.0     12.3 / 9.5 / 13.0 either side
 *   fwd   0%   0%   0%   0%   0%   0%
 *   asc  off:dwell throughout
 * </pre>
 *
 * <p>The measured rate matches the vanilla clamp exactly, which is what makes this a mechanism
 * rather than a correlation. The chain: the face was eaten through into a ladder shaft, so
 * {@code tickCreepIntoWall} — which presses only when a wanted block stands ahead at body
 * height — stood down and {@code fwd} fell from 85% to 0. Nothing then held the body, and it
 * sank. Feet Y changed every tick, so {@code LayerDwellPolicy} restarted the layer clock every
 * tick, so {@code dwelling} stayed true, so {@link VerticalChoicePolicy#choose} rule 1 returned
 * STAY and the ascent was locked out of the whole descent. Meanwhile mining carried on, because
 * of the premise above, aiming at mass that was receding upward ({@code cmt} 11 to 19).
 *
 * <p>It also ends the body ten blocks below a five-block band, which is the exact entry
 * condition {@link StrandedEscapePolicy} was written for. The ladder is upstream of the strand.
 *
 * <h2>What holds and what does not</h2>
 *
 * <p>Three vertical motions are possible on a climbable and only one of them is a slide:
 * sinking at the clamp, climbing at +0.2 when forward presses the body into the ladder, and
 * standing still under sneak. Only the first invalidates "holds position", so only the first
 * changes any decision — the original premise stays correct for the other two.
 */
class LadderSlidePolicyTest {

    /** Vanilla's clamp, from the 26.2 bytecode. */
    private static final double VANILLA_SLIDE = -0.15;
    private static final double VANILLA_CLIMB = 0.2;

    @Test
    void off_a_climbable_the_stance_does_not_apply() {
        assertEquals(LadderSlidePolicy.Stance.OFF,
            LadderSlidePolicy.stance(false, false, VANILLA_SLIDE));
        assertEquals(LadderSlidePolicy.Stance.OFF,
            LadderSlidePolicy.stance(false, true, 0.0));
    }

    @Test
    void sinking_at_the_vanilla_clamp_is_a_slide() {
        assertEquals(LadderSlidePolicy.Stance.SLIDING,
            LadderSlidePolicy.stance(true, false, VANILLA_SLIDE));
    }

    @Test
    void climbing_up_the_ladder_is_not_a_slide() {
        assertEquals(LadderSlidePolicy.Stance.HELD,
            LadderSlidePolicy.stance(true, false, VANILLA_CLIMB));
    }

    @Test
    void standing_still_on_a_ladder_is_not_a_slide() {
        // The sneak case, and the premise the original comment was right about.
        assertEquals(LadderSlidePolicy.Stance.HELD,
            LadderSlidePolicy.stance(true, false, 0.0));
    }

    @Test
    void feet_on_the_floor_at_the_foot_of_a_ladder_is_not_a_slide() {
        assertEquals(LadderSlidePolicy.Stance.HELD,
            LadderSlidePolicy.stance(true, true, VANILLA_SLIDE));
    }

    @Test
    void the_slide_threshold_is_a_boundary_not_a_range() {
        double t = LadderSlidePolicy.SLIDE_DY;
        assertEquals(LadderSlidePolicy.Stance.HELD, LadderSlidePolicy.stance(true, false, t));
        assertEquals(LadderSlidePolicy.Stance.SLIDING,
            LadderSlidePolicy.stance(true, false, t - 0.001));
    }

    @Test
    void the_threshold_sits_between_stillness_and_the_vanilla_clamp() {
        // Tied to the constant it exists to detect: loose enough that float noise around zero
        // is not a slide, tight enough that the real clamp always is.
        assertTrue(LadderSlidePolicy.SLIDE_DY < 0.0);
        assertTrue(LadderSlidePolicy.SLIDE_DY > VANILLA_SLIDE);
    }

    @Test
    void holds_position_is_true_only_for_a_climbable_that_is_not_sliding() {
        // This is the term that replaces `!onClimbable()` at the airborne sites, so its shape
        // matters: OFF must read false, or the airborne test would change meaning for every
        // player who is merely in the air.
        assertFalse(LadderSlidePolicy.holdsPosition(false, false, 0.0));
        assertTrue(LadderSlidePolicy.holdsPosition(true, false, 0.0));
        assertTrue(LadderSlidePolicy.holdsPosition(true, false, VANILLA_CLIMB));
        assertFalse(LadderSlidePolicy.holdsPosition(true, false, VANILLA_SLIDE));
    }

    @Test
    void arrest_is_asked_exactly_when_the_body_is_sliding() {
        assertTrue(LadderSlidePolicy.arrest(true, false, VANILLA_SLIDE));
        assertFalse(LadderSlidePolicy.arrest(true, false, 0.0));
        assertFalse(LadderSlidePolicy.arrest(true, true, VANILLA_SLIDE));
        assertFalse(LadderSlidePolicy.arrest(false, false, VANILLA_SLIDE));
    }

    // --- holding the body is not mining at full speed -----------------------

    /**
     * The distinction that cost 13% of mining ticks, pinned so it cannot be lost again.
     *
     * <p>{@link LadderSlidePolicy#holdsPosition} answers a MOVEMENT question — is the body
     * staying where it is vertically — and a ladder pressed into answers yes. It was then
     * wired into {@code TargetSelector}'s {@code airborne} term, which feeds a veto on
     * targets the tool cannot take in one hit. That is a MINING SPEED question, and vanilla
     * answers it with {@code onGround()} and nothing else: the last operation of
     * {@code Player.getDestroySpeed} in the 26.2 bytecode is
     * {@code invokevirtual onGround:()Z ; ldc 5.0f ; fdiv}. A ladder is not ground, so the
     * body mines at a fifth of its speed while hanging on one — and the veto, told the body
     * was not airborne, let the selector commit to blocks that then took three ticks each.
     *
     * <p>Measured on the live mine before the fix: {@code corr(airborne share, gb rate)} of
     * +0.81 at t=14.1, the strongest term in the module's telemetry; the gb rate ran 0.25
     * with the body grounded and 0.65 above 30% airborne, and four windows sat at 100%
     * airborne with zero jumps and zero takeoffs — a body standing on a ladder.
     */
    @Test
    void a_ladder_holds_the_body_and_still_mines_at_a_fifth_speed() {
        boolean onClimbable = true, onGround = false;
        double still = 0.0;

        assertTrue(LadderSlidePolicy.holdsPosition(onClimbable, onGround, still),
            "the movement question: a ladder pressed into does hold the body");
        assertFalse(LadderSlidePolicy.minesAtFullSpeed(onClimbable, onGround, still),
            "the mining question: vanilla divides by 5 unless onGround, whatever holds it");
    }

    @Test
    void only_the_ground_mines_at_full_speed() {
        for (boolean climbable : new boolean[]{false, true}) {
            for (double dy : new double[]{-0.5, 0.0, 0.5}) {
                assertTrue(LadderSlidePolicy.minesAtFullSpeed(climbable, true, dy),
                    "on the ground, whatever else is true");
                assertFalse(LadderSlidePolicy.minesAtFullSpeed(climbable, false, dy),
                    "off the ground, whatever else is true");
            }
        }
    }
}
