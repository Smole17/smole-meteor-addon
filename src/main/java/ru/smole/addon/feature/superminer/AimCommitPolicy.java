package ru.smole.addon.feature.superminer;

import java.util.List;

/**
 * Whether the Sweep miner must <em>latch</em> a target — hold the aim on it until it
 * leaves the candidate pool, which is what breaking it does — instead of releasing it
 * the moment the crosshair arrives.
 *
 * <p>Sweep is a glide-and-cross machine: it flies the crosshair from endpoint to
 * endpoint at {@code sweep-speed} and vanilla breaks whatever it crosses. Its release
 * condition is ARRIVAL, and that is a sound definition of "done with this block" under
 * exactly two assumptions, both of them silent:
 *
 * <ul>
 *   <li><b>The block is a full block wide</b>, i.e. wider than the arrival tolerance
 *       testing it — otherwise the sweep declares arrival while the crosshair is still
 *       off the outline and glides away from a block it never touched. That is
 *       {@link SubCubeAimPolicy}, and this class keeps its answer verbatim.</li>
 *   <li><b>The block falls in the tick the crosshair touches it.</b> Sweep is tuned to
 *       advance about one block-width per tick — that is what {@code sweep-speed} means
 *       — so one tick per block is all the model has to give. Vanilla accumulates
 *       {@code destroyProgress} only while the crosshair stays on the SAME block and
 *       resets it on every switch, so a block that needs a RUN of consecutive ticks
 *       gets a single tick of progress, loses it, and is crossed again on the next
 *       pass. It never breaks, however many times the sweep goes over it.</li>
 * </ul>
 *
 * <p>The second assumption held on the mine the mode was measured on — everything there
 * is hardness 0.0–0.2 and one-shot — and it is invisible until it does not. A diamond
 * block under a stone pickaxe with Efficiency III is ~36 ticks: the sweep arrives,
 * declares the pass spent, picks a fresh far endpoint and glides off, and the reported
 * symptom is the head jerking between endpoints while nothing comes down. Hold mode was
 * unaffected because it aims at one block and rests on it, which is precisely what a
 * multi-tick break needs.
 *
 * <p><b>Both reasons are the same failure of the same model — "this target needs the
 * crosshair to STAY" — so they share one latch.</b> The latch already exists for the
 * size half; this class is only the predicate that opens it, widened by the speed half.
 * A one-shot full cube answers false to both and takes the tuned lawnmower path
 * untouched, so the ~20 BPS measurement stands where it was taken.
 *
 * <p>Note what this is <em>not</em>: it is not a tighter arrival tolerance. Tightening
 * arrival makes the sweep commit harder to a far endpoint, which is the opposite of what
 * a target the crosshair cannot hold on needs — measured, and reverted, on 2026-08-07;
 * see {@link SubCubeAimPolicy#arrivalDeg}. A latch says "stay on THIS block", which is
 * the thing actually wanted.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class AimCommitPolicy {

    private AimCommitPolicy() {}

    /**
     * Ticks of crosshair time one pass of the sweep gives a block. It is one by
     * construction: {@code sweep-speed} is tuned so the head advances about one
     * block-width per tick (its own setting description says so), so a block is under
     * the crosshair for one tick of a pass and no more.
     */
    public static final int ONE_SHOT_TICKS = 1;

    /**
     * Whether the glide-and-cross model can take this block down <em>in passing</em>.
     *
     * @param breakTicks the tool's expected break time for the block, in ticks, as
     *                   {@link BreakTiming#classify} estimates it. Zero means "no
     *                   estimate" — the scanner could not measure a break delta — and
     *                   counts as crossable: absence of an estimate is not evidence of
     *                   slowness, and latching on it would park the head on a block
     *                   nothing says we can break.
     */
    public static boolean crossable(int breakTicks) {
        return breakTicks <= ONE_SHOT_TICKS;
    }

    /**
     * Whether the sweep must latch this target instead of releasing it on arrival.
     *
     * @param halfExtent smallest half-extent of the block's outline bounding box, in
     *                   blocks — 0.5 for any full cube
     * @param breakTicks the tool's expected break time for the block, in ticks
     */
    public static boolean commits(double halfExtent, int breakTicks) {
        return SubCubeAimPolicy.subCube(halfExtent) || !crossable(breakTicks);
    }

    /**
     * Whether anything in reach can be taken in passing at all.
     *
     * <p>The turn-worth floor prices a swing against the cheaper pass the head could make
     * instead. When nothing in the pool is crossable there is no cheaper pass: every
     * option is a stand-and-grind on one block, the corridor between them is worth
     * nothing, and all the floor can do is refuse the only productive thing on offer and
     * walk the miner off a face that is perfectly workable. Same shape of exemption, and
     * the same reasoning, as the dead-aim one.
     */
    public static boolean anyCrossable(List<SweepAimController.Candidate> pool) {
        for (SweepAimController.Candidate c : pool) {
            if (crossable(c.breakTicks())) return true;
        }
        return false;
    }
}
