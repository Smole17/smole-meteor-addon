package ru.smole.addon.feature.superminer;

/**
 * Makes the turn-worth veto answer for its own premise.
 *
 * <p>{@link SweepPassPolicy#turnWorth} refuses a pass that does not pay for the head-turn
 * it costs, and {@code onTurnRefused} then bars MINING for a beat so the body can
 * <em>walk to a better face instead</em>. That trade is the whole justification for the
 * refusal: leaving one block behind is cheap only because the ticks buy a denser one
 * somewhere else.
 *
 * <p>Nothing checked that the ticks bought anything. Observed 2026-08-04 at a mine wall:
 * with the nearest candidate 52 degrees off the head, {@code turnWorth(1, 52)} is 0.0145
 * against a floor band of 0.029–0.048, so the refusal is <em>deterministic</em> — no draw
 * of the jitter can pass it. The escape then walked to the stand spot for the next
 * cluster, which is the cell the body already occupied (from there ~19 candidates were in
 * reach — that is precisely why the head had nothing near it), and
 * {@code Walker#moveToward} released every key at its "already close enough" threshold.
 * Twenty ticks later the latch expired onto bit-identical geometry and refused again. The
 * log reads the loop straight off: {@code state M2 W18}, {@code froze 18},
 * {@code why wedge 18}, {@code wlk dir 18}, {@code turn 1/0 <h1 a52>}, 0.0 BPS, second
 * after second. Every watchdog that might have broken it — the two stall counters, the
 * body pin, the 60-tick no-progress clock — is a consecutive-tick counter that
 * {@code enterState} zeroes, and none can mature inside a 2-tick mining episode.
 *
 * <p>Auditing it after the fact turned out to be half the answer. The premise is usually
 * decidable at the moment the bet is made — {@code mineBeatsWalk} is the module's own
 * "is a denser face worth leaving this one for", and when it says <em>mine here</em> there
 * is no walk to wait on. The 2026-08-04 field log shows it saying so on every barred tick
 * (that is what {@code why wedge} means), so each refusal spent a full second discovering
 * something already known. {@link #refused(double, double, boolean)} therefore takes the
 * premise as an argument and writes a hopeless refusal off on the spot.
 *
 * <p>So the fuse: a refusal anchors the body position, and an escape that fails to move
 * the body off that anchor is written off. The veto is suspended, the sweep takes the
 * cheap pass it was refusing, and the module mines instead of deliberating. The
 * suspension lifts the moment the body genuinely gets somewhere — mining creeps it
 * forward within a few blocks — so the veto is live again for the next face and keeps
 * doing the job it was built for.
 *
 * <p>The measurement is DISPLACEMENT, deliberately, and not the geometry that produced
 * it. A body that never left its cell and a body pressed against the wall half a block
 * short are the same fact for this purpose — the walk was not an alternative — and the
 * field log cannot distinguish them anyway.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class TurnVetoFuse {

    /**
     * How far the body must get from the refusal anchor to prove the escape was real.
     * A block, squared. Sub-block wobble is the same stand spot, and counting it would
     * leave the livelock exactly where it was.
     */
    public static final double MOVED_SQ = 1.0;

    /**
     * Escape ticks at the anchor before the refusal is written off. Short on purpose:
     * the escape is {@code WEDGE_ESCAPE_TICKS} = 20 ticks long and a walk that is going
     * to move at all has moved well inside six, so waiting out the whole window would
     * spend three quarters of it proving something already known.
     */
    public static final int PROOF_TICKS = 6;

    private boolean armed;
    private double anchorX;
    private double anchorZ;
    private int stationaryTicks;
    private boolean suspended;

    /**
     * A pass was refused, from here. Starts (or restarts) the proof window.
     *
     * <p>{@code walkOnOffer} is the bet's premise, asked at the moment it is made:
     * {@code mineBeatsWalk} is the module's own answer to "is there a denser face
     * worth leaving this one for", and when it says <em>mine here</em> the walk the
     * refusal is about to spend a second on does not exist. There is nothing for a
     * proof window to establish in that case, so the veto is written off on the spot
     * rather than after six ticks of standing still — and the caller skips the escape
     * entirely, which is the whole second the 2026-08-04 log was losing to this.
     *
     * <p>Note the asymmetry: a false premise is decidable up front, a true one is
     * not. A denser face really being on offer does not mean the body can get to it,
     * so that case still earns its window and is audited by displacement below.
     */
    public void refused(double x, double z, boolean walkOnOffer) {
        armed = true;
        anchorX = x;
        anchorZ = z;
        stationaryTicks = 0;
        if (!walkOnOffer) suspended = true;
    }

    /**
     * One tick of body position.
     *
     * <p>Displacement is checked whatever the state, so the suspension lifts as soon as
     * the body gets somewhere; the proof window only advances while an escape is actually
     * in flight, so a miner standing still because it is busy breaking a block — the
     * healthiest thing it does — never blows the fuse.
     *
     * @param escaping whether a refusal's escape window is still barring MINING
     * @return {@code true} on the single tick the escape is written off, so the caller can
     *         end that escape early instead of standing out the rest of it
     */
    public boolean tick(double x, double z, boolean escaping) {
        if (!armed) return false;

        double dx = x - anchorX;
        double dz = z - anchorZ;
        if (dx * dx + dz * dz >= MOVED_SQ) {
            // The body got somewhere. Whether it was this escape or the mining that
            // followed one, the refusal's premise is testable again.
            clear();
            return false;
        }

        if (!escaping || suspended) return false;
        if (++stationaryTicks < PROOF_TICKS) return false;
        suspended = true;
        return true;
    }

    /** Whether the next pick must skip the turn-worth floor. */
    public boolean vetoSuspended() {
        return suspended;
    }

    /** Disarm: no refusal is outstanding and the veto is live. */
    public void clear() {
        armed = false;
        suspended = false;
        stationaryTicks = 0;
    }
}
