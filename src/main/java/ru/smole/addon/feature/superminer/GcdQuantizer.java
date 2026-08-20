package ru.smole.addon.feature.superminer;

/**
 * Snaps an aim onto the lattice a mouse can actually produce.
 *
 * <p>Vanilla turns the player in exactly one place, and that place quantises. Read out of
 * the 26.2 client bytecode rather than from memory:
 *
 * <ul>
 *   <li>{@code MouseHandler.turnPlayer} builds {@code d0 = sensitivity * 0.6 + 0.2},
 *       cubes it, scales by {@code 8.0}, and multiplies the accumulated mouse counts by
 *       the result.</li>
 *   <li>{@code Entity.turn} multiplies what it is handed by {@code 0.15f} and <em>adds</em>
 *       it to {@code yRot} (and to {@code yRotO}).</li>
 * </ul>
 *
 * <p>The accumulator counts raw mouse counts, so every yaw or pitch delta a player can put
 * on the wire is an integer multiple of {@link #quantum} — 0.15 degrees at the default
 * sensitivity. A driver that assigns float degrees emits deltas off that lattice, and the
 * spacing of rotation deltas is precisely what an anticheat's aim processor measures.
 *
 * <p><b>The delta is quantised, never the absolute angle.</b> The head does not own the
 * yaw: a server rotation teleport, or the player's own mouse before the camera was taken
 * over, leaves it at an arbitrary value. The {@code angle -= angle % gcd} form seen in
 * other clients snaps that offset away — a jump no driver asked for — and, rounding toward
 * zero every time, also leaves the head systematically short of every target it is sent
 * to. Adding a whole number of steps to whatever the live angle is has neither problem and
 * produces the same lattice on the wire, because the wire carries deltas.
 *
 * <p><b>And no remainder is carried between frames.</b> The caller hands in an ABSOLUTE
 * command — where the head should point, computed independently of where it is — so the
 * gap {@code want - live} already contains whatever the previous frame could not emit.
 * Banking that remainder a second time double-counts it: a head held against an
 * off-lattice target steps one quantum past, is asked back, and dithers there forever. A
 * real mouse lying still emits no deltas at all, so that dither is its own tell, and at a
 * block boundary it is also a break the crosshair keeps handing back. Statelessness is the
 * fix, and it is why this is a pure function rather than an object.
 *
 * <p>Accuracy costs nothing worth counting: at {@code sweep-speed} 500 the head travels 25
 * degrees a tick and the quantum is 0.15.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class GcdQuantizer {

    private GcdQuantizer() {}

    /** {@code MouseHandler.turnPlayer}'s sensitivity curve. */
    private static final double SENSITIVITY_SCALE = 0.6;
    private static final double SENSITIVITY_BASE = 0.2;
    private static final double MOUSE_SCALE = 8.0;
    /** {@code Entity.turn}'s degrees-per-unit. */
    private static final float TURN_SCALE = 0.15f;

    /**
     * The smallest rotation step vanilla can produce at this sensitivity, in degrees.
     *
     * @param sensitivity {@code Options.sensitivity()}, 0.0 to 1.0 (0.5 is the default,
     *                    shown in the options screen as 100%)
     */
    public static float quantum(double sensitivity) {
        double d0 = sensitivity * SENSITIVITY_SCALE + SENSITIVITY_BASE;
        return (float) (d0 * d0 * d0 * MOUSE_SCALE * TURN_SCALE);
    }

    /**
     * The commanded angle, rounded to the nearest angle reachable from {@code live} by a
     * whole number of mouse steps.
     *
     * @param live the angle the head is at now — what the last frame put on the wire
     * @param want the angle the driver is asking for, absolute
     * @param gcd  the quantum from {@link #quantum}; a non-positive or non-finite one
     *             passes {@code want} straight through, since a NaN on the wire is
     *             Grim's {@code BadPacketsD} and its source comment reads "// Ban."
     */
    public static float quantise(float live, float want, float gcd) {
        if (!(gcd > 0f)) return want;
        float delta = want - live;
        if (!Float.isFinite(delta)) return want;
        return live + (float) (Math.rint(delta / gcd) * gcd);
    }
}
