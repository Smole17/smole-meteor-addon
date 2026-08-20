package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A mouse cannot produce an arbitrary rotation, and the head must not either.
 *
 * <p>Vanilla turns the player in exactly one place. {@code MouseHandler.turnPlayer}
 * builds {@code d0 = sensitivity * 0.6 + 0.2}, cubes it, scales by 8.0 and hands
 * {@code accumulatedDX * d0^3 * 8.0} to {@code Entity#turn}, which multiplies by
 * {@code 0.15f} and ADDS the result to {@code yRot}. {@code accumulatedDX} counts raw
 * mouse counts, so every legitimate yaw delta on the wire is an integer multiple of
 *
 * <pre>(sensitivity * 0.6 + 0.2)^3 * 8.0 * 0.15</pre>
 *
 * — 0.15 degrees at the default sensitivity. An aim driver that assigns float degrees
 * emits deltas off that lattice, which is the thing anticheat rotation processors
 * measure. Both constants above were read out of the 26.2 client bytecode, not from
 * memory.
 *
 * <p><b>The quantisation is applied to the DELTA, never to the absolute angle.</b> The
 * live yaw need not be on the lattice at all — a server rotation teleport, or the
 * player's own mouse before the head was taken over, puts it anywhere — and
 * {@code angle -= angle % gcd} would both snap that away (a jump no driver asked for)
 * and, rounding toward zero every time, leave the head systematically short of every
 * target it was sent to.
 *
 * <p><b>And it carries no residual.</b> The caller hands in an ABSOLUTE command — the
 * driver computes where the head should point, independently of where it is — so the
 * gap {@code want - live} already contains whatever the previous frame could not emit.
 * Banking that remainder a second time makes a head held against an off-lattice target
 * walk one quantum past it, get asked back, and dither there forever. Nothing to carry
 * means nothing to reset, which is why this is a pure function.
 */
class GcdQuantizerTest {

    /** Grim's {@code AimModulo360} predicate, as mirrored in {@link AimModulo360Test}. */
    private static boolean grimFlagsModulo360(float prevRawDelta, float rawDelta, float newYaw) {
        return newYaw < 360f && newYaw > -360f
            && Math.abs(rawDelta) > 320f
            && Math.abs(prevRawDelta) < 30f;
    }

    /** Every step between successive emitted angles is an integer multiple of the quantum. */
    private static void assertOnLattice(List<Float> angles, float gcd) {
        for (int i = 1; i < angles.size(); i++) {
            float delta = angles.get(i) - angles.get(i - 1);
            float steps = delta / gcd;
            assertEquals(Math.round(steps), steps, 1e-2f,
                "frame " + i + ": delta " + delta + " is not a multiple of " + gcd);
        }
    }

    /** Fly an ABSOLUTE command trajectory through the quantiser the way the head driver
     *  does — the command is computed from the clock, never from where the head landed —
     *  and collect the angles that would go on the wire. */
    private static List<Float> follow(float start, float perFrame, int frames, float gcd) {
        List<Float> out = new ArrayList<>();
        float live = start;
        out.add(live);
        for (int i = 1; i <= frames; i++) {
            live = GcdQuantizer.quantise(live, start + perFrame * i, gcd);
            out.add(live);
        }
        return out;
    }

    // === The quantum ======================================================

    @Test
    void quantum_matches_the_vanilla_formula_at_default_sensitivity() {
        // (0.5 * 0.6 + 0.2)^3 * 8 * 0.15 = 0.5^3 * 8 * 0.15 = 0.15
        assertEquals(0.15f, GcdQuantizer.quantum(0.5), 1e-6f);
    }

    @Test
    void quantum_matches_the_vanilla_formula_across_the_slider() {
        assertEquals(0.05145f, GcdQuantizer.quantum(0.25), 1e-6f);
        assertEquals(0.6144f, GcdQuantizer.quantum(1.0), 1e-6f);
        // Sensitivity 0 is a real slider position and must not produce a zero quantum:
        // d0 is 0.2 there, not 0, so vanilla still moves the head.
        assertTrue(GcdQuantizer.quantum(0.0) > 0f);
    }

    // === The lattice ======================================================

    @Test
    void every_emitted_delta_is_a_multiple_of_the_quantum() {
        // A sweep glide: the command advances 25 degrees a tick, which is what
        // sweep-speed 500 asks for, and none of its landings are on the lattice.
        float gcd = GcdQuantizer.quantum(0.5);
        assertOnLattice(follow(12.345f, 25f / 3f, 60, gcd), gcd);
    }

    @Test
    void a_live_angle_off_the_lattice_still_yields_a_lattice_delta() {
        // The head does not own the yaw: a rotation teleport can leave it anywhere.
        // Quantising the ABSOLUTE would snap it, which is a jump the driver never asked
        // for; quantising the DELTA leaves the offset intact and still emits a legal step.
        float gcd = GcdQuantizer.quantum(0.5);
        float live = 41.0731f;

        float out = GcdQuantizer.quantise(live, live + 5f, gcd);

        float delta = out - live;
        assertEquals(Math.round(delta / gcd), delta / gcd, 1e-2f);
        assertTrue(Math.abs(delta) > gcd, "expected a real turn, got " + delta);
    }

    @Test
    void the_emitted_angle_keeps_the_live_offset_rather_than_snapping_to_the_lattice() {
        // Sharper form of the above: the output is NOT congruent to zero mod the quantum.
        // It is the live angle plus a whole number of steps, offset and all.
        float gcd = GcdQuantizer.quantum(0.5);
        float live = 41.0731f;

        float out = GcdQuantizer.quantise(live, live + 5f, gcd);

        float offGrid = Math.abs(out / gcd - Math.round(out / gcd));
        assertTrue(offGrid > 0.05f,
            "output was snapped onto the absolute lattice: " + out);
    }

    // === Following a command ==============================================

    @Test
    void a_command_finer_than_the_quantum_is_followed_not_dropped() {
        // 0.1 degrees a frame is smaller than the 0.15 quantum. Emitting nothing would
        // freeze the head; emitting a full step every frame would run it 50% fast. It has
        // to track the ramp.
        float gcd = GcdQuantizer.quantum(0.5);
        List<Float> yaws = follow(0f, 0.1f, 100, gcd);

        assertEquals(10f, yaws.get(yaws.size() - 1), gcd);
        assertOnLattice(yaws, gcd);
    }

    @Test
    void a_held_target_is_reached_and_then_left_alone() {
        // The invariant a carried residual breaks. Held against an off-lattice target the
        // head must arrive within a quantum and then STOP: a real mouse lying still emits
        // no deltas at all, so a one-quantum dither at rest is its own tell — and at a
        // block boundary it is also a break the crosshair keeps handing back.
        float gcd = GcdQuantizer.quantum(0.5);
        final float target = 7.3211f;

        float live = 0f;
        List<Float> settled = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            live = GcdQuantizer.quantise(live, target, gcd);
            if (i >= 10) settled.add(live);
        }

        assertEquals(target, live, gcd);
        for (float yaw : settled) {
            assertEquals(settled.get(0), yaw, 1e-6f,
                "the head is still moving " + settled.size() + " frames after arriving");
        }
    }

    // === Interaction with the invariant AimModulo360 tests hold ===========

    @Test
    void crossing_the_seam_never_flags_AimModulo360() {
        // The quantiser only ever ADDS a delta, so it cannot introduce the wrapped-absolute
        // jump Grim's AimModulo360 keys on — including from an accumulated yaw two full
        // turns in, which is where a head taken over from the player's own mouse starts.
        float gcd = GcdQuantizer.quantum(0.5);
        List<Float> yaws = follow(725f, 3f, 40, gcd);

        float prevRawDelta = 0f;
        for (int i = 1; i < yaws.size(); i++) {
            float rawDelta = yaws.get(i) - yaws.get(i - 1);
            assertFalse(grimFlagsModulo360(prevRawDelta, rawDelta, yaws.get(i)),
                "AimModulo360 flags at frame " + i);
            prevRawDelta = rawDelta;
        }
    }

    // === Degenerate input =================================================

    @Test
    void a_non_positive_quantum_passes_the_aim_through_untouched() {
        // Defensive: nothing in the settings can produce this, but a zero quantum would
        // otherwise divide by zero and put a NaN on the wire, which is BadPacketsD.
        assertEquals(12.3456f, GcdQuantizer.quantise(10f, 12.3456f, 0f), 1e-6f);
        assertEquals(12.3456f, GcdQuantizer.quantise(10f, 12.3456f, Float.NaN), 1e-6f);
    }
}
