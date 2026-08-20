package ru.smole.addon.feature.superminer;

/**
 * Whether an empty candidate pool means "stop mining" or "climb out of this hole".
 *
 * <h2>The defect</h2>
 *
 * <p>Over a 541-second session on 2026-08-19 the module spent 170 seconds — <b>31.4% of wall
 * clock</b> — at 0.0 BPS, in four runs of 58s, 55s, 43s and 14s. Split by mine-regen cycle, one
 * cycle mined 230 of its 244 seconds and another 96 of 96, while three consecutive cycles in
 * between mined 5, 27 and 13 seconds out of 60, 85 and 56. The mine was not worked out — the body
 * was in the wrong place.
 *
 * <p>All four begin identically. A fall of {@code dY -8.9} inside a single window; the scan set
 * collapsing from over 1400 blocks to 4; then {@code depth 10/5 c100%} — the body ten blocks below
 * the tracked cycle top against a {@code max-depth} of 5, descent cap engaged for the whole window.
 * {@code TargetSelector#sweepOnlyCrumbsLeft} reads the empty neighbourhood, the crumb-stop in
 * {@code MinerStateMachine#tick} parks the module, and nothing moves again until the server's mine
 * reset teleports the player {@code dY +20.5} back to the top.
 *
 * <h2>Why it deadlocks</h2>
 *
 * <p>The escape from "below the working band" already exists and is already armed:
 * {@link VerticalChoicePolicy#choose} answers {@link VerticalChoicePolicy.Choice#UP} on
 * {@code capped} alone, rule 2, written for exactly this. What stops it is one gate upstream —
 * {@code AscentGovernor#compute} refuses with {@code off:state} whenever the module is not
 * MINING — and IDLE is the state the crumb-stop has just forced. Every freeze window in that
 * session reads {@code asc off:state}, including after the layer-dwell clock has run out to
 * {@code 60/60} and rule 1 no longer holds anything back.
 *
 * <p>So: MINING needs candidates, candidates need the band, the band needs the climb, and the
 * climb needs MINING. Only the server breaks it.
 *
 * <h2>Why parking is wrong here specifically</h2>
 *
 * <p>The crumb-stop is right about what it was written for. Grinding scattered leftovers is a
 * tell, and when the body stands where it belongs and the mass is gone, stopping is correct. The
 * reasoning inverts once the body has fallen out of its own band: <b>standing still is precisely
 * what cannot fix position</b>. And it is the worse tell of the two — a character motionless for
 * 58 seconds that then resumes at 17 BPS reads far louder than the crumbs it declined.
 *
 * <h2>Why it is bounded</h2>
 *
 * <p>Not every strand has a way up: sheer walls, or a pocket with nothing carvable. An escape that
 * cannot succeed would burn as long as the park it replaced, so it gets a budget and then falls
 * back to parking — the old behaviour, and a safe one. Ten seconds is several carve deadlines
 * (a carve holds 60 ticks) without approaching the minute-long dead run being replaced.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class StrandedEscapePolicy {

    private StrandedEscapePolicy() {}

    /**
     * Ticks the escape may run before giving up and parking after all.
     *
     * <p>200 — ten seconds. Long enough for several carve columns to be tried and abandoned
     * (a carve deadline is 60 ticks), short enough that a strand with no way up costs a fifth
     * of the ~60-second dead run it replaces rather than all of it.
     */
    public static final int ESCAPE_BUDGET_TICKS = 200;

    /**
     * Whether to climb out instead of parking.
     *
     * @param depth      blocks below the tracked cycle top; the {@code depth} numerator in the
     *                   diagnostics line
     * @param maxDepth   the configured band, {@code max-depth}; zero or less disables the cap
     *                   entirely, and with no band there is nothing to be below
     * @param ticksSpent consecutive ticks already spent escaping this strand
     */
    public static boolean escaping(int depth, int maxDepth, int ticksSpent) {
        if (maxDepth <= 0) return false;
        // The edge counts. It was read as "the deepest LEGAL level, not an overshoot" and
        // parked there, which cost a measured 265 seconds at 0.02 BPS on 2026-08-20 with
        // `depth 16/16 c100%` held for 96% of it. At the edge the descent cap is engaged by
        // definition -- down is refused -- so a body with nothing left at that level is as
        // stranded as one below it, and up is the only direction still open.
        if (depth < maxDepth) return false;
        return ticksSpent < ESCAPE_BUDGET_TICKS;
    }
}
