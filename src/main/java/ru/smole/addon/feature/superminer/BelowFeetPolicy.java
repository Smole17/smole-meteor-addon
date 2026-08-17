package ru.smole.addon.feature.superminer;

/**
 * The below-feet brakes, as one question.
 *
 * <p>Two rules govern a block under the feet and they were written a day apart:
 * {@link FloorScopePolicy} scopes a refused descent to the sinking column plus the deep
 * ring, and {@link StepDownPolicy#mayMineFooting} spares the footing of the cell the body
 * is walking into while the layer dwell says this layer is unfinished. Every place that
 * decides anything about a low block has to ask BOTH — «the candidate set, the break gate
 * and the body must refuse the same blocks, or the miner simply does through one what it
 * was forbidden through another.»
 *
 * <p><b>The break gate asked only the first, and that is the reported unintentional
 * descent</b> (2026-08-17): «когда SuperMiner вскапывает блок в ногах, он опускает голову
 * чуть вниз, вскапывает блок ниже ног перед собой и падает в эту дыру». The aim chain never
 * nominates that block — {@code TargetSelector#stanceAllows} has asked both rules since the
 * day the second one landed — but the sweep does not break what it aims at, it breaks what
 * the crosshair crosses, and the attack key is held continuously. Mining a feet-level face
 * pitches the head down at it by construction; the tick that face breaks, the ray carries on
 * into the cell behind it and comes to rest on that cell's floor, which
 * {@link FloorScopePolicy} hands over freely — one layer down, not the player's own column.
 * One graze digs the pit the dwell exists to not dig, and the creep steps into it as soon as
 * the dwell lifts. {@link BreakBlocker#FLOOR}'s javadoc named both rules from the start; only
 * one of them was ever asked.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes; the world probes that produce
 * {@code ownColumn}, {@code depthBelowFeet} and {@code inWalkPath} stay in the runtime.
 */
public final class BelowFeetPolicy {

    private BelowFeetPolicy() {}

    /**
     * Whether a block below the feet may be broken this tick — by aim, by graze, by anything.
     *
     * @param descentAllowed  {@code DescentGovernor#floorAllowed}, every vertical brake folded
     *                        into one permission
     * @param ownColumn       the block shares the player's X and Z: breaking it lowers the body
     * @param depthBelowFeet  layers below the feet, {@code 1} for the block directly underfoot;
     *                        zero or less is not a floor block at all and is never refused here
     * @param inWalkPath      the block is the footing of a cell the body is walking toward —
     *                        {@link StepDownPolicy#inPath}, measured off the live yaw
     * @param dwellHolding    {@code DescentGovernor#dwelling}, the pace the operator set
     */
    public static boolean mineable(boolean descentAllowed, boolean ownColumn, int depthBelowFeet,
                                   boolean inWalkPath, boolean dwellHolding) {
        // These are descent brakes and nothing else: at or above the feet they say nothing.
        if (depthBelowFeet <= 0) return true;
        if (!FloorScopePolicy.mineable(descentAllowed, ownColumn, depthBelowFeet)) return false;
        // Only the layer immediately under the feet can be stepped into, so nothing deeper is
        // the footing rule's business — charging the deep ring for it would quietly re-delete
        // a slice of the ring that fixed the 1x2 corridor.
        return StepDownPolicy.mayMineFooting(depthBelowFeet == 1 && inWalkPath, dwellHolding);
    }
}
