package ru.smole.addon.feature.superminer;

/**
 * Which movement keys to hold while walking toward a target the body is not yet
 * facing — the fix for "сначала только поворачивается, и только потом бежит".
 *
 * <p>Both walkers used to gate travel on the head. {@code SuperMiner.moveToward}
 * and {@code PathExecutor.tick} each begin the tick by comparing the body yaw to
 * the walk heading and, while that error exceeds ~30&nbsp;degrees, release
 * forward, sprint and jump and return. The turn that has to clear the gate is an
 * eased glide capped at 320&nbsp;deg/s whose 0.25&nbsp;s ease-in is re-armed on
 * every entry into WALKING, so a 180&nbsp;degree retarget spends ~0.59&nbsp;s
 * rooted to the spot and then switches forward <em>and</em> sprint on in a single
 * tick. It looks exactly like what it is: a turret that pivots first and only
 * then remembers it has legs.
 *
 * <p>The obvious alternative — hold W and let the mouse do the steering — was
 * rejected on purpose. A player who wants to go somewhere behind them does not
 * run forward along a slow arc either; they walk off in the new direction while
 * their view catches up. Steering with the head alone also couples aim to
 * travel, which is precisely the coupling the rotation work has been prising
 * apart.
 *
 * <p>The real insight is that Minecraft movement is <b>digital</b>.
 * {@code KeyboardInput.tick} builds a {@code PlayerInput} out of the raw key
 * states, so the only travel directions that physically exist are the eight WASD
 * octants, and every one of them is measured <em>relative to the body yaw</em>.
 * A heading 90&nbsp;degrees off the body is not "unreachable until the head
 * turns" — it is the A key. So the answer is not a better gate, it is no gate:
 * quantise the desired bearing onto those eight octants and press the keys that
 * name it. The body leaves on the correct heading on the very first tick, the
 * head turns at its own human rate alongside, and because the quantisation is a
 * function of the shrinking error the emitted key pattern converges on its own —
 * back, to strafe, to forward-plus-strafe, to plain W — which is what a real
 * player's key trace looks like when they turn while running.
 *
 * <p>Sprint rides along with forward for a vanilla reason rather than a stylistic
 * one: {@code ClientPlayerEntity.canStartSprinting} requires
 * {@code hasForwardMovement()}, so sprint is simply not available in the strafe
 * and back bands and asking for it there would be a tell.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes. The caller keeps
 * ownership of the keybinds; this decides only what the tick should look like.
 */
public final class WalkSteerPolicy {

    private WalkSteerPolicy() {}

    /**
     * Half-width of one WASD octant: the boundary between "straight" and
     * "diagonal". The eight octants are 45&nbsp;degrees wide by construction —
     * W, WD, D, SD, S, SA, A, WA — so the nearest-octant rounding boundary sits
     * at half of that. Nothing is tunable here; it is the geometry of the
     * keyboard.
     */
    public static final float OCTANT_HALF_DEG = 22.5f;

    /**
     * Widest heading error that still holds W, hence the widest error that can
     * sprint: vanilla {@code canStartSprinting} requires
     * {@code hasForwardMovement()}. It is one and a half octants — the outer
     * edge of the WD/WA diagonal — so it is derived from
     * {@link #OCTANT_HALF_DEG} rather than chosen.
     */
    public static final float FORWARD_LIMIT_DEG = 67.5f;

    /**
     * Outer edge of the pure-strafe (A/D) band, one octant beyond
     * {@link #FORWARD_LIMIT_DEG}. Past it the travel direction has a backward
     * component and S must join in.
     */
    private static final float STRAFE_LIMIT_DEG = FORWARD_LIMIT_DEG + 2f * OCTANT_HALF_DEG;

    /**
     * Outer edge of the SA/SD back-diagonal band, one octant beyond
     * {@link #STRAFE_LIMIT_DEG}. Past it the target is behind the body and the
     * strafe key drops out, leaving plain S.
     */
    private static final float BACK_LIMIT_DEG = STRAFE_LIMIT_DEG + 2f * OCTANT_HALF_DEG;

    /** One tick of movement keys. strafe: -1 = left (A), 0 = none, +1 = right (D). */
    public record Steer(boolean forward, boolean back, int strafe, boolean sprintOk) {}

    /**
     * The key combination that travels closest to the requested bearing without
     * waiting for the head.
     *
     * <p>Boundaries are inclusive downward: an error of exactly
     * {@link #OCTANT_HALF_DEG} is still plain W, exactly
     * {@link #FORWARD_LIMIT_DEG} is still a forward diagonal, and so on. That
     * choice is deliberate — it keeps the wider, faster band on the boundary and
     * stops a heading that hovers on an edge from chattering between two key
     * patterns tick after tick.
     *
     * @param yawErrorDeg signed heading error: the travel bearing minus the body
     *                    yaw, in Minecraft yaw convention (positive = the target
     *                    lies to the player's right). Any magnitude; wrapped
     *                    internally, so an unwrapped difference of raw yaws may
     *                    be passed straight in.
     */
    public static Steer steer(float yawErrorDeg) {
        // A heading that is not a number is not a heading. Every band comparison below is
        // false for NaN, so without this it fell through to the last line and commanded a
        // full backpedal — the body running away from the target at walking speed, which
        // is a far worse answer to "I do not know where the target is" than standing still.
        if (!Float.isFinite(yawErrorDeg)) return new Steer(false, false, 0, false);
        float e = wrapDegrees(yawErrorDeg);
        float a = Math.abs(e);
        int s = e > 0f ? 1 : -1;

        if (a <= OCTANT_HALF_DEG) return new Steer(true, false, 0, true);
        if (a <= FORWARD_LIMIT_DEG) return new Steer(true, false, s, true);
        if (a <= STRAFE_LIMIT_DEG) return new Steer(false, false, s, false);
        if (a <= BACK_LIMIT_DEG) return new Steer(false, true, s, false);
        return new Steer(false, true, 0, false);
    }

    /**
     * The Minecraft yaw that points along a world-space horizontal direction, for
     * callers holding a vector rather than a bearing. Matches the module's own
     * convention ({@code SuperMiner.yawTo}, {@code WalkMath}), so the result is an
     * absolute yaw and is <em>not</em> pre-wrapped — subtract the body yaw and
     * hand the difference to {@link #steer(float)}, which wraps.
     *
     * @return {@link Float#NaN} for a zero-length vector, where no bearing exists
     */
    public static float bearingOf(double dx, double dz) {
        if (dx == 0d && dz == 0d) return Float.NaN;
        return (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
    }

    /** Signed shortest representation of an angle, in [-180, 180) — the same
     *  wrap {@code SweepAimController} uses, so a half-turn normalises to -180. */
    private static float wrapDegrees(float degrees) {
        float wrapped = degrees % 360f;
        if (wrapped >= 180f) wrapped -= 360f;
        if (wrapped < -180f) wrapped += 360f;
        return wrapped;
    }
}
