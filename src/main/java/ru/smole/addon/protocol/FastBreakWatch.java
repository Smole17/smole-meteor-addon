package ru.smole.addon.protocol;

/**
 * Grim's {@code checks/impl/breaking/FastBreak}, run on this client against its own
 * outgoing packets, so the number the server console prints can be read here instead of
 * guessed at.
 *
 * <p><b>Why a mirror and not another guard.</b> Everything else in this package DROPS
 * packets the server would have discarded anyway; nothing here can do that, because every
 * packet FastBreak reads is one the server acts on. So this watches and reports. The point
 * is that FastBreak has two halves and only one of them was ever answered:
 *
 * <ul>
 *   <li><b>The delay half</b>, keyed on START_DIGGING: {@code now - lastFinishBreak}, with
 *       a decay above 275 ms and {@code 300 - delay} added below it. That is the half
 *       {@link ru.smole.addon.feature.superminer.FastBreakCooldownPolicy} stands off from,
 *       and the alert for it reads {@code delay=...ms}.
 *   <li><b>The break half</b>, keyed on FINISHED_DIGGING: how long the break actually took
 *       against how long the tool says it should have. Its alert reads {@code diff=...ms},
 *       and that is the one this client was flagged with — 2026-08-20, {@code diff=48.0ms}
 *       and {@code diff=206.0ms}, both {@code type=calcite}.
 * </ul>
 *
 * <p><b>The single break context is the hazard.</b> Grim keeps one {@code startBreak} and
 * one {@code maximumBlockDamage}, and EVERY START_DIGGING overwrites both — whatever block
 * it names. A module that names blocks of its own therefore re-times whatever vanilla is
 * grinding: the grind's finish gets measured from the module's start, a few milliseconds
 * earlier, against the module's block. 48 ms of "advantage" is exactly a 50 ms prediction
 * measured over a 2 ms interval, which is what two packets flushed in one tick look like.
 *
 * <p>Faithful to {@code Grim@2.0} including the parts that look like mistakes — the
 * {@code targetBlockPosition == null ? 50 : 0} credit (Grim's own comment there is
 * "{@code ???}"), the clamp running before the branch that grows the balance, and
 * {@code startBreak} being re-stamped by a finish as well as a start. A mirror that
 * corrected them would not be a mirror.
 *
 * <p>One approximation: Grim's {@code BlockBreakSpeed.getBlockDamage} is not ported. The
 * caller supplies damage-per-tick from the client's own {@code getDestroyProgress}, which
 * is the same formula over the same inputs.
 *
 * <p>Pure — no Minecraft types, no clock of its own.
 */
public final class FastBreakWatch {

    /** {@code blockBreakBalance > 1000} / {@code blockDelayBalance > 1000}. */
    public static final double FLAG_MS = 1000.0;
    /** A start this long after the last finish is "close enough" and decays instead. */
    public static final double CLOSE_ENOUGH_DELAY_MS = 275.0;
    /** What Grim believes a human leaves between breaks. */
    public static final double NOMINAL_GAP_MS = 300.0;
    /** A finish this much ahead of prediction is "close enough" and decays instead. */
    public static final double CLOSE_ENOUGH_DIFF_MS = 25.0;

    /** {@code targetBlockPosition != null} — whether a break has ever been opened. */
    private boolean haveTarget;
    private long startBreakMs;
    /**
     * {@code lastFinishBreak}. Grim starts it at 0 against a wall-clock millisecond count,
     * so the first start of a session is a delay of decades; this is that, without needing
     * a real epoch.
     */
    private long lastFinishMs = Long.MIN_VALUE / 4;
    private double maxDamage;

    private double delayBalance;
    private double breakBalance;

    private int delayFlags;
    private int breakFlags;
    private double lastDiffMs;
    private double worstDiffMs;

    /**
     * A START_DESTROY_BLOCK went out.
     *
     * @param damagePerTick what one tick takes off this block with what is in hand — the
     *                      client's {@code BlockState.getDestroyProgress}, which already
     *                      carries the five-fold penalty for being off the ground
     */
    public void start(long nowMs, double damagePerTick) {
        // Grim's own "???": the first break of a session is credited one tick it did not
        // spend. Every later one is measured from the instant the packet arrives.
        startBreakMs = nowMs - (haveTarget ? 0 : 50);
        haveTarget = true;
        maxDamage = damagePerTick;

        double breakDelay = nowMs - lastFinishMs;
        if (breakDelay >= CLOSE_ENOUGH_DELAY_MS) delayBalance *= 0.9;
        else delayBalance += NOMINAL_GAP_MS - breakDelay;

        if (delayBalance > FLAG_MS) delayFlags++;
        clamp();
    }

    /**
     * A swing went out. Grim re-reads the block's damage off every animation packet and
     * keeps the MAXIMUM, which is how a body that lands mid-grind stops looking fast.
     */
    public void swing(double damagePerTick) {
        if (haveTarget) maxDamage = Math.max(maxDamage, damagePerTick);
    }

    /** A STOP_DESTROY_BLOCK went out — Grim's FINISHED_DIGGING. */
    public void finish(long nowMs) {
        if (!haveTarget) return;

        double predictedMs = Math.ceil(1 / maxDamage) * 50;
        double realMs = nowMs - startBreakMs;
        double diff = predictedMs - realMs;
        lastDiffMs = diff;
        if (diff > worstDiffMs) worstDiffMs = diff;

        // Clamped BEFORE the branch below, exactly as Grim does it: the balance that flags
        // is therefore one diff above the clamp, which is why an alert can read 1206.
        clamp();

        if (diff < CLOSE_ENOUGH_DIFF_MS) breakBalance *= 0.9;
        else breakBalance += diff;

        if (breakBalance > FLAG_MS) breakFlags++;

        lastFinishMs = startBreakMs = nowMs;
    }

    /** Forget the session — a world change makes every timestamp meaningless. */
    public void reset() {
        haveTarget = false;
        startBreakMs = 0;
        lastFinishMs = Long.MIN_VALUE / 4;
        maxDamage = 0;
        delayBalance = 0;
        breakBalance = 0;
        delayFlags = 0;
        breakFlags = 0;
        lastDiffMs = 0;
        worstDiffMs = 0;
    }

    public double delayBalanceMs() {
        return delayBalance;
    }

    public double breakBalanceMs() {
        return breakBalance;
    }

    /** How many times the delay half would have alerted — the {@code delay=} message. */
    public int delayFlags() {
        return delayFlags;
    }

    /** How many times the break half would have alerted — the {@code diff=} message. */
    public int breakFlags() {
        return breakFlags;
    }

    /** The most recent {@code predicted - real}; positive means faster than the tool allows. */
    public double lastDiffMs() {
        return lastDiffMs;
    }

    /** The largest such advantage seen since the last {@link #reset()}. */
    public double worstDiffMs() {
        return worstDiffMs;
    }

    private void clamp() {
        // Grim's clamp is max(1000, transactionPing) either way; ping is not observable
        // here and only ever widens it, so the narrow bound is the honest one to mirror.
        breakBalance = Math.clamp(breakBalance, -FLAG_MS, FLAG_MS);
        delayBalance = Math.clamp(delayBalance, -FLAG_MS, FLAG_MS);
    }
}
