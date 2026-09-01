package ru.smole.addon.feature.superminer;

import java.util.Random;

/**
 * Slow noise, for variation measured in minutes rather than ticks.
 *
 * <p>The same Ornstein-Uhlenbeck process {@link RotationJitter} uses — mean-reverting, clamped
 * to [-1, 1] — with a time constant six hundred times longer. {@code RotationJitter} exists to
 * make a single head movement look unrehearsed; this exists to make an HOUR of mining look
 * unrehearsed, which is a different problem with a different frequency.
 *
 * <p>Three channels. Two horizontal ones make a preference direction, which is what bends the
 * face's heading and leaves it ragged. One scalar decides how much of a layer the miner is
 * willing to leave behind before going down. Vertical drift is deliberately absent: the Y axis
 * belongs to the descent governor, and a preference that tilted would fight it.
 *
 * <p><b>Both readouts clamp here, not at the call site.</b> The budget is what keeps the
 * throughput ceiling intact — see the spec's arithmetic — so a readout that could overshoot on
 * an unlucky draw would turn a guarantee into a hope. {@link #biasDeg} is also ONE-SIDED: it
 * only ever penalises, never discounts, so two candidates can differ by at most one budget.
 * A two-sided bias would let them differ by two and would silently double the cost the ceiling
 * was computed against.
 *
 * <p>Pure; no Minecraft types, so it is unit-tested.
 */
public final class DriftField {

    /**
     * Three minutes. Long enough that a heading is recognisably the same for a stretch of
     * mining, short enough that it is recognisably different a quarter of an hour later.
     */
    public static final double TAU_SEC = 180.0;

    /**
     * The shipped {@code drift-bias}, in degrees — ZERO, because the band it would spend
     * from has never been measured in the field.
     *
     * <p>The band is real. A hop between neighbouring blocks on a face is
     * {@link AimCostPolicy#hopDeg}(3.0) = 16.3 degrees at the working stand-off, which is
     * under {@code SweepRetargetPolicy.MIN_STROKE_DEG} (35) and under
     * {@code MinerStateMachine.SWEEP_MAX_STROKE_DEG} (50), so no bell opens and no
     * {@code max-turn-speed} cap applies: the head crosses it at the flat
     * {@code sweep-speed / 20}, 25 deg/tick at the shipped 500. That leaves about 8.7
     * degrees before the turn costs a second tick, and about 18.7 before it would open a
     * bell and slow the head instead.
     *
     * <p>Two drafts got that arithmetic wrong before it settled. The first claimed 25
     * deg/tick and 8.7 free, was right, and stated no reason — so it could not be checked.
     * The second reached for {@link AimCostPolicy#headDegPerTick}, got 10.19, and concluded
     * the headroom was −6.1; that function prices a RETARGET STROKE of 35 degrees or more,
     * where the bell and the cap both bite, and is simply the wrong function for a
     * 16-degree hop. A default picked off either draft would have been picked off arithmetic
     * nobody had verified, which is the actual reason this is 0 — not that the band is
     * missing.
     *
     * <p>So the feature ships inert and the operator opts in with a measurement in front of
     * them: run at 0, read the diagnostics' BPS against their own computed ceiling, raise
     * it, and read again. Lives here rather than in {@code MinerSettings} so the pure tests
     * can assert against the value that actually ships — {@code MinerSettings} carries
     * Meteor types and cannot be reached from a unit test.
     */
    public static final double DEFAULT_BIAS_DEG = 0.0;

    private static final double NOISE = Math.sqrt(0.5 / TAU_SEC);

    private final Random random;

    private double nx;
    private double nz;
    private double ns;

    public DriftField(Random random) {
        this.random = random;
    }

    /**
     * Step the walk forward. The clock is the CLIENT TICK and nothing else: the one caller,
     * {@code SuperMiner.onTick}, passes the literal 0.05, which is 3600 times below
     * {@link #TAU_SEC}. {@link RotationJitter} clamps its step because it runs off the
     * render frame and a stalled frame there is a step comparable to its 0.30s tau; there is
     * no such exposure here, and a clamp against an argument that is a compile-time constant
     * would be a guard nothing can trip. A non-positive step is still refused, because that
     * one IS reachable — a paused or rewound clock.
     */
    public void advance(double dtSec) {
        if (dtSec <= 0) return;
        nx = step(nx, dtSec);
        nz = step(nz, dtSec);
        ns = step(ns, dtSec);
    }

    private double step(double n, double dt) {
        n += -(dt / TAU_SEC) * n + NOISE * Math.sqrt(dt) * random.nextGaussian();
        if (n > 1.0) return 1.0;
        if (n < -1.0) return -1.0;
        return n;
    }

    /**
     * What this field adds to the cost of a block lying in the horizontal direction
     * {@code (dirX, dirZ)}, in degrees.
     *
     * <p>Zero for a block dead in the preferred direction, {@code budgetDeg} for one dead
     * against it, and in between for everything else. The direction need not be a unit vector.
     */
    public double biasDeg(double dirX, double dirZ, double budgetDeg) {
        if (!(budgetDeg > 0)) return 0.0;
        double dirLen = Math.sqrt(dirX * dirX + dirZ * dirZ);
        if (!(dirLen > 0)) return 0.0;

        double px = nx, pz = nz;
        double pLen = Math.sqrt(px * px + pz * pz);
        if (!(pLen > 0)) return 0.5 * budgetDeg;
        if (pLen > 1.0) { px /= pLen; pz /= pLen; }

        double dot = (px * dirX + pz * dirZ) / dirLen;
        if (dot > 1.0) dot = 1.0;
        if (dot < -1.0) dot = -1.0;
        return (1.0 - dot) * 0.5 * budgetDeg;
    }

    /** How many reachable blocks the miner may leave above before descending, in [0, max]. */
    public int leftover(int maxLeftover) {
        if (maxLeftover <= 0) return 0;
        double u = (ns + 1.0) * 0.5;
        int v = (int) Math.floor(u * (maxLeftover + 1));
        if (v < 0) return 0;
        return Math.min(maxLeftover, v);
    }

    /** Back to rest — module toggled, or a fresh session. */
    public void reset() {
        nx = nz = ns = 0.0;
    }
}
