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
     * The shipped {@code drift-bias}, in degrees. Lives here rather than in {@code
     * MinerSettings} so the pure ceiling test can assert against the value that actually
     * ships — {@code MinerSettings} carries Meteor types and cannot be reached from a
     * unit test.
     */
    public static final double DEFAULT_BIAS_DEG = 6.0;

    private static final double NOISE = Math.sqrt(0.5 / TAU_SEC);

    /**
     * Longest step the integrator will take in one call, in seconds. {@link RotationJitter}
     * caps at 0.25s against a 0.30s tau; the same ratio here would be minutes, which is
     * pointless — five seconds is far below tau and still absorbs a lag spike without the
     * walk jumping.
     */
    private static final double MAX_DT = 5.0;

    private final Random random;

    private double nx;
    private double nz;
    private double ns;

    public DriftField(Random random) {
        this.random = random;
    }

    public void advance(double dtSec) {
        if (dtSec <= 0) return;
        if (dtSec > MAX_DT) dtSec = MAX_DT;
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
