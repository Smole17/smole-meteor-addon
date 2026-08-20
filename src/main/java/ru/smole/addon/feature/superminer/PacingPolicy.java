package ru.smole.addon.feature.superminer;

/**
 * Stop moving when the moving has stopped meaning anything.
 *
 * <h2>What this answers</h2>
 *
 * <p>A wedged body kept walking. Measured 2026-08-20 with the strand escape sending it at a
 * destination it could see: {@code spd 5.6 b/s} with {@code depth 16/16} unchanged and
 * {@code 0.0 BPS}, window after window — eleven blocks of path in two seconds and nothing to
 * show for it, because the path was a circuit. Reported from the seat as "безумно ходит на
 * одном месте и прыгает вокруг блока... если упоролся в такой фрагмент — лучше стоять, не
 * подавать вида бота".
 *
 * <h2>This reverses a judgement recorded in this codebase</h2>
 *
 * <p>{@link StrandedEscapePolicy} argues the opposite in as many words: "a character motionless
 * for 58 seconds that then resumes at 17 BPS reads far louder than the crumbs it declined". That
 * was reasoning; this is the seat having now watched both and judged the pacing worse. A person
 * who cannot get at anything stands and looks around. A person does not jog a two-block circuit
 * for a minute. The operator watching the character is the authority on which reads worse, and
 * they have said.
 *
 * <p>Note the two are not actually in conflict about the same thing. The escape's argument is
 * against parking INSTEAD OF TRYING; this fires only after the trying has demonstrably become a
 * circuit. The escape still gets its attempt, and its budget, first.
 *
 * <h2>Why the ratio and not the speed</h2>
 *
 * <p>Speed alone cannot tell a walk from a circuit — a productive approach and a loop both read
 * 5 b/s. What separates them is that one of them arrives: PATH travelled against NET
 * displacement. Requiring real path behind the verdict is what keeps an ordinary shuffle — a
 * creep into a wall and a step back — from freezing the module.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class PacingPolicy {

    private PacingPolicy() {}

    /** Blocks of path that must be behind a verdict, so a shuffle is not mistaken for a circuit. */
    public static final double MIN_PATH = 4.0;

    /** Net displacement at or under which that path was a circuit rather than a journey. */
    public static final double MAX_NET = 1.5;

    /**
     * Ticks to stand still once caught.
     *
     * <p>100 — five seconds. Long enough to read as a person stopping rather than a stutter,
     * short enough that a mine reset or a neighbour opening a wall is picked up promptly. The
     * strand's own budget and re-arm cycle continue underneath it, so this bounds a single
     * hold and never the whole response.
     */
    public static final int STILL_TICKS = 100;

    /**
     * Whether the movement of the last window was a circuit.
     *
     * @param pathTravelled   blocks actually walked in the window
     * @param netDisplacement straight-line distance between where it started and where it ended
     */
    public static boolean pacing(double pathTravelled, double netDisplacement) {
        if (pathTravelled < MIN_PATH) return false;
        return netDisplacement <= MAX_NET;
    }

    /** Whether a hold is still running. */
    public static boolean holding(int stillTicksLeft) {
        return stillTicksLeft > 0;
    }
}
