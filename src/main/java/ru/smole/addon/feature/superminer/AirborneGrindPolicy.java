package ru.smole.addon.feature.superminer;

/**
 * Drop the grind on the tick the body touches down.
 *
 * <p><b>What this is for.</b> Grim's {@code FastBreak} has two halves and only the first was
 * ever answered. {@link FastBreakCooldownPolicy} covers {@code blockDelayBalance} — the 300 ms
 * between breaks, alerted as {@code delay=...ms}. The other half, {@code blockBreakBalance},
 * is keyed on FINISHED_DIGGING and asks whether the block came off faster than the tool allows:
 *
 * <pre>
 * predicted = ceil(1 / maximumBlockDamage) * 50      // ms, stamped at the START
 * real      = now - startBreak                       // ms, measured at the FINISH
 * if (predicted - real &gt;= 25) balance += predicted - real;   // flag above 1000
 * </pre>
 *
 * <p><b>The mechanism is the airborne penalty, and it is entirely about the LANDING.</b>
 * {@code Player.getDestroySpeed} divides by five off the ground, so calcite goes from 1.11
 * damage a tick to 0.222 — one tick to five. A grind opened while falling tells Grim to expect
 * 250 ms. The body lands, the next {@code continueDestroyBlock} adds a full 1.11 at once, the
 * block comes off, and Grim sees a 250 ms break done in 50. That is {@code diff = 200}, and six
 * of them clear a balance of 1000. Live alerts: {@code diff=48}, {@code 151}, {@code 206}, all
 * {@code type=calcite}.
 *
 * <p><b>Measured, not reasoned.</b> Over 93 windows with the balance mirrored client-side
 * ({@link ru.smole.addon.protocol.FastBreakWatch}), the balance grew in 12 windows and <b>all 12
 * had grinds in them</b> ({@code gf} mean 4.2, airborne 24%); it was flat in 81, {@code gf} mean
 * 0.8. Not one growth window had {@code gf 0}. This also falsified the first hypothesis — that
 * the module's own named breaks re-timed vanilla's grinds through Grim's single break context.
 * They would, but {@code grindInFlight} already keeps them out.
 *
 * <p><b>Why this is an EDGE and not a blanket refusal.</b> The first fix released the attack key
 * for every airborne tick. It worked — FastBreak went to zero flags — and it cost far more than
 * it had to. The attack key is the only veto this module has over the CROSSHAIR aperture, so
 * releasing it stops vanilla breaking as well as us, and airborne mining is not worthless:
 * measured at <b>0.454 breaks per mining tick</b> against 0.905 grounded. Turning that into ~0
 * is what produced "в моменте он может повертеть головой будто пытается вскопать, но не
 * вскопать блоки" — over 258 windows, the ones where the head swept at speed and nothing broke
 * ran <b>49.7% of their mining ticks with the key released and 56% airborne</b>, against 9.3%
 * and 10% in the productive ones. The head kept gliding because the head driver never hears
 * about the veto.
 *
 * <p>Only ONE tick actually matters: the first grounded tick, where the stale 250 ms prediction
 * meets a full tick of grounded damage. Dropping the grind there sends an ABORT and zeroes the
 * progress, so the next tick opens a fresh break on a grounded body — {@code startDestroyBlock}
 * takes the block outright and emits a START and nothing else. <b>No FINISHED_DIGGING is ever
 * sent, so neither half of the check can be fed</b>, and the cost is one tick per landing
 * instead of every tick in the air.
 *
 * <p>The ABORT is safe: Grim's {@code WrongBreak} cancel branch flags a cancel at a position
 * that is not the one currently being broken, and this cancels exactly the block in flight.
 *
 * <p>Pure so it can be unit-tested without Minecraft on the classpath.
 */
public final class AirborneGrindPolicy {

    private AirborneGrindPolicy() {}

    /**
     * Whether the attack key must be released this tick to throw away a grind the body opened
     * in the air.
     *
     * <p>Sampled at the head of the tick, so {@code onGround} is the state as of the end of the
     * previous tick and {@code wasAirborne} is the tick before that. The first tick that reads
     * grounded is therefore also the first tick whose {@code continueDestroyBlock} would see
     * full-speed damage — exactly the one to take away.
     *
     * @param wasAirborne   the previous sample said the body was off the ground
     * @param onGround      {@code Player.onGround()} now
     * @param grindInFlight {@code MultiPlayerGameMode.isDestroying()} — there is progress to lose
     */
    public static boolean dropsGrind(boolean wasAirborne, boolean onGround, boolean grindInFlight) {
        if (!onGround) return false;
        if (!wasAirborne) return false;
        return grindInFlight;
    }
}
