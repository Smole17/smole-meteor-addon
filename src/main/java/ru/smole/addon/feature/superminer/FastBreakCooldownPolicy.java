package ru.smole.addon.feature.superminer;

/**
 * How long a NAMED break stands off after vanilla grinds a block out.
 *
 * <h2>The hole this closes</h2>
 *
 * <p>{@link PositionBreakPolicy} rests on one fact: {@code startDestroyBlock} never reads
 * {@code destroyDelay}, so a named break is not capped by vanilla's post-break window. That
 * is true, and it is also why the named break can put a packet somewhere no vanilla client
 * would — one tick after a grind finished, rather than six.
 *
 * <p>Grim's {@code FastBreak} is armed in a stock install (it is NOT
 * {@code experimental = true}, unlike {@code MultiBreak}, {@code FarBreak},
 * {@code RotationBreak} and {@code NoSwingBreak}) and reads, at every START:
 *
 * <pre>
 *   double breakDelay = System.currentTimeMillis() - lastFinishBreak;
 *   if (breakDelay &gt;= 275) blockDelayBalance *= 0.9;
 *   else                    blockDelayBalance += 300 - breakDelay;
 *   if (blockDelayBalance &gt; 1000) flag();
 * </pre>
 *
 * <p>{@code lastFinishBreak} is stamped only by a {@code FINISHED_DIGGING}. A block the tool
 * one-shots emits a START and nothing else, so <b>the whole one-shot stream is invisible to
 * this check</b> — which is why naming one-shot blocks a tick apart is free. What is not free
 * is the first START after a GRIND: it is measured against that grind's finish, and below
 * 275 ms the balance has no decay term at all, so consecutive grinds accumulate without
 * bound. Simulated against the ported check: a named break one tick after each grind finish
 * flags on the sixth grind, and even a four-tick stand-off flags on the twenty-second.
 *
 * <h2>Why 300 and not 275</h2>
 *
 * <p>275 ms is where the balance starts decaying; 300 ms is what vanilla itself spends
 * ({@code destroyDelay = 5}, plus the finish tick, at 50 ms a tick). Sitting on the threshold
 * would make the client's timing distribution a tighter one than any real player's, and the
 * 25 ms of headroom is also what absorbs the network jitter between the client clock this
 * class reads and the arrival clock Grim reads. Spending exactly what vanilla spends makes
 * the named break indistinguishable from the crosshair break it stands in for, and it costs
 * 4.4% of mining ticks — measured, that being the whole of {@code dly} on this mine.
 *
 * <h2>Detecting the finish</h2>
 *
 * <p>Vanilla stamps {@code destroyDelay = 5} at exactly one place a survival client can
 * reach: the {@code destroyProgress >= 1.0F} branch of {@code continueDestroyBlock} (offset
 * 369 in the 26.2 bytecode). It cannot be re-stamped while it is already counting, because
 * the method returns at its own {@code destroyDelay > 0} guard first. So a RISING edge on
 * the field is a grind finishing, and nothing else is.
 *
 * <p>The caller samples at the head of the tick and vanilla stamps later in the same one, so
 * the edge is seen a tick late and the stand-off is a tick long. That is the conservative
 * direction, and it is left as-is rather than corrected: the cost is one tick per grind, and
 * the alternative is a second clock to keep in step with vanilla's.
 *
 * <p>Milliseconds rather than ticks because Grim's are wall-clock
 * ({@code System.currentTimeMillis()}), so a client that counted ticks would drift against
 * it under lag. {@code MinerClock.nowMs()} is monotonic, which is what makes the subtraction
 * below safe without a wrap guard.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class FastBreakCooldownPolicy {

    private FastBreakCooldownPolicy() {}

    /** No grind has finished yet this session — not an instant, and not an epoch either. */
    public static final long NEVER = Long.MIN_VALUE;

    /** Vanilla's own gap between a grind finishing and the next break starting. */
    public static final long MIN_GAP_MS = 300L;

    /**
     * Whether vanilla just ground a block out.
     *
     * @param previousDestroyDelay {@code destroyDelay} as read on the previous tick
     * @param destroyDelay         {@code destroyDelay} as read now
     */
    public static boolean grindFinished(int previousDestroyDelay, int destroyDelay) {
        return destroyDelay > previousDestroyDelay;
    }

    /**
     * Whether a named break must still stand off.
     *
     * @param nowMs              {@code MinerClock.nowMs()}
     * @param lastGrindFinishMs  when the last rising edge was seen, or {@link #NEVER}
     */
    public static boolean cooling(long nowMs, long lastGrindFinishMs) {
        return cooling(nowMs, lastGrindFinishMs, MIN_GAP_MS);
    }

    /**
     * The same question with the gap supplied, so the stand-off can be measured against the
     * server's own console rather than assumed.
     *
     * <p>Its price is not fixed — it scales with how often the tool GRINDS. On a mine the tool
     * one-shots it cost 4.4% of mining ticks; on gravel with an iron shovel, where every block
     * is a grind and a custom Haste enchantment one-shots only while it happens to be procced,
     * it was measured at <b>0.241 refused named breaks per mining tick</b> — and it refuses them
     * precisely in the window after a grind, which is where a Haste proc is most likely to be
     * waiting. That is expensive enough to be worth testing rather than assuming, which is what
     * a gap of 0 is for.
     *
     * @param gapMs stand-off in milliseconds; 0 or less switches it off
     */
    public static boolean cooling(long nowMs, long lastGrindFinishMs, long gapMs) {
        if (gapMs <= 0) return false;
        if (lastGrindFinishMs == NEVER) return false;
        return nowMs - lastGrindFinishMs < gapMs;
    }
}
