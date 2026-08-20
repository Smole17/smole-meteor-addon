package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The glide, given the whole chain instead of one endpoint.
 *
 * <p><b>The measurement.</b> {@code SweepAimController.glide} lands exactly on its target and
 * then returns that same point for every later frame in the tick — the command's velocity
 * drops to zero the instant it arrives. The target is rewritten once per tick
 * ({@code MinerStateMachine} writes {@code rotTargetYaw}) while the glide is integrated once
 * per rendered FRAME, so a 20 Hz supply feeds a 60-144 Hz integrator. Measured over 1327
 * mining windows: the head reads 245 deg/s against a 500 deg/s setting and a mean 12 degrees
 * to the target against a 25 deg/tick budget — it arrives in ~24 ms and idles ~26 ms. Duty
 * cycle 0.49, and nothing in the rotation stack is throttling it.
 *
 * <p>The chain is already computed and already in glide order ({@code sweepChain}); it was
 * simply never handed to the head. Walking it instead of stopping at its first point is the
 * whole change, and the property that matters is the last test here: <b>given enough path,
 * the head travels its entire budget every frame.</b>
 *
 * <p>Yaw is continuous — never reduced mod 360 — for the reason
 * {@link SweepAimController#continuousYaw} gives: a wrapped absolute assigned across the seam
 * emits a ~360 degree raw delta that Grim's {@code AimModulo360} keys on, even though the
 * crosshair does not visibly move.
 */
class SweepPathGlideTest {

    private static final float EPS = 1e-3f;

    /** A path of three waypoints 10 degrees apart in yaw, starting 10 from the origin. */
    private static float[] yaws() {
        return new float[]{10f, 20f, 30f};
    }

    private static float[] pitches() {
        return new float[]{0f, 0f, 0f};
    }

    @Test
    void a_budget_short_of_the_first_leg_interpolates_and_holds_the_index() {
        SweepPathGlide.Landing l = SweepPathGlide.advance(0f, 0f, yaws(), pitches(), 0, 4f);
        assertEquals(4f, l.yaw(), EPS);
        assertEquals(0f, l.pitch(), EPS);
        assertEquals(0, l.index());
    }

    @Test
    void a_budget_that_exactly_covers_a_leg_lands_on_the_waypoint_and_advances() {
        SweepPathGlide.Landing l = SweepPathGlide.advance(0f, 0f, yaws(), pitches(), 0, 10f);
        assertEquals(10f, l.yaw(), EPS);
        assertEquals(1, l.index());
    }

    @Test
    void a_budget_spanning_two_legs_carries_the_remainder_into_the_third() {
        // 10 + 10 consumed, 5 left over — the head must be 5 degrees into the last leg, not
        // parked on waypoint 1. This is the idling the class exists to remove.
        SweepPathGlide.Landing l = SweepPathGlide.advance(0f, 0f, yaws(), pitches(), 0, 25f);
        assertEquals(25f, l.yaw(), EPS);
        assertEquals(2, l.index());
    }

    @Test
    void a_budget_longer_than_the_path_lands_on_the_last_point_and_reports_exhausted() {
        SweepPathGlide.Landing l = SweepPathGlide.advance(0f, 0f, yaws(), pitches(), 0, 500f);
        assertEquals(30f, l.yaw(), EPS);
        assertEquals(3, l.index());
        assertTrue(l.exhausted(3));
    }

    @Test
    void it_resumes_from_the_index_it_was_given() {
        SweepPathGlide.Landing l = SweepPathGlide.advance(20f, 0f, yaws(), pitches(), 2, 4f);
        assertEquals(24f, l.yaw(), EPS);
        assertEquals(2, l.index());
    }

    @Test
    void pitch_travels_with_yaw_along_the_leg() {
        // A leg of 3 yaw and 4 pitch is 5 degrees long; half a budget takes half of each.
        SweepPathGlide.Landing l = SweepPathGlide.advance(
            0f, 0f, new float[]{3f}, new float[]{4f}, 0, 2.5f);
        assertEquals(1.5f, l.yaw(), EPS);
        assertEquals(2.0f, l.pitch(), EPS);
        assertEquals(0, l.index());
    }

    @Test
    void a_path_crossing_the_seam_stays_continuous() {
        // From 170 to -170 is +20 the short way. The head must read 190, not -170: a wrapped
        // absolute here is a 340 degree raw step on the wire for a crosshair that moved 20.
        SweepPathGlide.Landing l = SweepPathGlide.advance(
            170f, 0f, new float[]{-170f}, new float[]{0f}, 0, 50f);
        assertEquals(190f, l.yaw(), EPS);
        assertEquals(1, l.index());
    }

    @Test
    void an_exhausted_or_empty_path_holds_position() {
        SweepPathGlide.Landing a = SweepPathGlide.advance(7f, 3f, new float[0], new float[0], 0, 25f);
        assertEquals(7f, a.yaw(), EPS);
        assertEquals(3f, a.pitch(), EPS);
        assertEquals(0, a.index());

        SweepPathGlide.Landing b = SweepPathGlide.advance(7f, 3f, yaws(), pitches(), 3, 25f);
        assertEquals(7f, b.yaw(), EPS);
        assertEquals(3f, b.pitch(), EPS);
        assertEquals(3, b.index());

        SweepPathGlide.Landing c = SweepPathGlide.advance(7f, 3f, null, null, 0, 25f);
        assertEquals(7f, c.yaw(), EPS);
        assertEquals(0, c.index());
    }

    @Test
    void a_zero_budget_moves_nothing_but_still_consumes_a_waypoint_already_reached() {
        // The head is standing exactly on waypoint 0. With no budget it cannot move, but
        // leaving the index behind would make the next frame re-aim at where it already is
        // and burn that frame too.
        SweepPathGlide.Landing l = SweepPathGlide.advance(10f, 0f, yaws(), pitches(), 0, 0f);
        assertEquals(10f, l.yaw(), EPS);
        assertEquals(1, l.index());
    }

    @Test
    void given_enough_path_the_head_travels_its_whole_budget() {
        // THE property. A long chain of 10-degree legs and a 25-degree budget must move the
        // head 25 degrees, every frame, with no arrival stop anywhere in it. This is the
        // 0.49 duty cycle going to 1.0.
        float[] ys = new float[20];
        float[] ps = new float[20];
        for (int i = 0; i < 20; i++) ys[i] = 10f * (i + 1);

        float yaw = 0f, pitch = 0f;
        int idx = 0;
        for (int frame = 0; frame < 5; frame++) {
            SweepPathGlide.Landing l = SweepPathGlide.advance(yaw, pitch, ys, ps, idx, 25f);
            float moved = SweepAimController.angularDistance(yaw, pitch, l.yaw(), l.pitch());
            assertEquals(25f, moved, EPS, "frame " + frame + " did not spend its budget");
            yaw = l.yaw();
            pitch = l.pitch();
            idx = l.index();
        }
        assertEquals(125f, yaw, EPS);
    }
}
