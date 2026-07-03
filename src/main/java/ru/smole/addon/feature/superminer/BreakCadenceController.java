package ru.smole.addon.feature.superminer;

import java.util.Random;

/**
 * Pure per-tick state machine that turns a block's {@link BreakTier} into a
 * human-paced {@link BreakAction}. Timing of the break itself is left to vanilla
 * (holding the attack key); this only decides tap-vs-hold, adds a reaction delay
 * before the first swing on a new block, an inter-block pause after a break, and a
 * bounded "wait to land" before mining a penalized block in the air. No Minecraft
 * types; the caller supplies the tier, ground state, and break signal.
 */
public final class BreakCadenceController {

    /** Sentinel for "no committed target this tick". */
    public static final long NO_TARGET = Long.MIN_VALUE;

    public record Config(
        boolean humanize,
        int reactionMinTicks,
        int reactionMaxTicks,
        int interBlockPauseMinTicks,
        int interBlockPauseMaxTicks,
        int tapSettleTicks,
        int maxAirborneWaitTicks
    ) {}

    private enum Phase { IDLE, REACTION, BREAKING, TAP_SETTLE, AIRBORNE_WAIT, PAUSE }

    private final Random random;
    private Phase phase = Phase.IDLE;
    private int counter = 0;
    private long engagedTargetId = NO_TARGET;

    public BreakCadenceController(Random random) {
        this.random = random;
    }

    /** Clear all state — call on MINING entry/exit. */
    public void reset() {
        phase = Phase.IDLE;
        counter = 0;
        engagedTargetId = NO_TARGET;
    }

    private int randRange(int min, int max) {
        if (max <= min) return Math.max(0, min);
        return min + random.nextInt(max - min + 1);
    }

    /**
     * @param cfg               tuning for delays, tap settle, and airborne wait.
     * @param targetId          committed target block id (BlockPos.asLong()), or {@link #NO_TARGET}.
     * @param tier              tier of the committed target (ignored when NO_TARGET).
     * @param onGround          whether the player is on the ground this tick.
     * @param allowAirborneBreak caller override: break in the air now even if penalized.
     * @param blockJustBroke    the block we were breaking last tick is gone this tick.
     */
    /** Back-compat: treat the crosshair as already on target (no arrival gate). */
    public BreakAction tick(Config cfg, long targetId, BreakTier tier,
                            boolean onGround, boolean allowAirborneBreak,
                            boolean blockJustBroke) {
        return tick(cfg, targetId, tier, onGround, allowAirborneBreak, blockJustBroke, true);
    }

    public BreakAction tick(Config cfg, long targetId, BreakTier tier,
                            boolean onGround, boolean allowAirborneBreak,
                            boolean blockJustBroke, boolean crosshairOnTarget) {
        // 1. The block we were breaking just broke → start an inter-block pause.
        if (blockJustBroke) {
            engagedTargetId = NO_TARGET;
            int pause = cfg.humanize()
                ? randRange(cfg.interBlockPauseMinTicks(), cfg.interBlockPauseMaxTicks()) : 0;
            if (pause > 0) {
                phase = Phase.PAUSE;
                counter = pause;
            } else {
                phase = Phase.IDLE;
            }
            return BreakAction.WAIT;
        }

        // 2. Serving an inter-block pause (runs even before the next target commits).
        if (phase == Phase.PAUSE) {
            if (--counter > 0) return BreakAction.WAIT;
            phase = Phase.IDLE;
        }

        // 3. Nothing to break.
        if (targetId == NO_TARGET) {
            phase = Phase.IDLE;
            engagedTargetId = NO_TARGET;
            return BreakAction.WAIT;
        }

        // 4. Waiting to land before a penalized airborne break.
        if (phase == Phase.AIRBORNE_WAIT) {
            if (onGround) {
                phase = Phase.IDLE; // landed → engage at full speed below
            } else if (allowAirborneBreak || --counter <= 0) {
                phase = Phase.BREAKING; // last resort: break slowly in the air
                return BreakAction.HOLD;
            } else {
                return BreakAction.WAIT;
            }
        }

        // 5. A genuinely new committed target → reaction delay before the first swing.
        if (targetId != engagedTargetId
                && phase != Phase.BREAKING && phase != Phase.TAP_SETTLE) {
            engagedTargetId = targetId;
            int reaction = cfg.humanize()
                ? randRange(cfg.reactionMinTicks(), cfg.reactionMaxTicks()) : 0;
            if (reaction > 0) {
                phase = Phase.REACTION;
                counter = reaction;
                return BreakAction.WAIT;
            }
            phase = Phase.IDLE; // engage immediately below
        }

        // 6. Serving a reaction delay.
        if (phase == Phase.REACTION) {
            if (--counter > 0) return BreakAction.WAIT;
            phase = Phase.IDLE;
        }

        // 7. A multi-tick break already in progress — hold means hold.
        if (phase == Phase.BREAKING) {
            return BreakAction.HOLD;
        }

        // 8. Settling after an instant tap.
        if (phase == Phase.TAP_SETTLE) {
            if (--counter > 0) return BreakAction.WAIT;
            phase = Phase.IDLE;
        }

        // Break-arrival gate: never start a fresh tap/hold until the crosshair
        // has actually reached the block — the eased transition can take longer
        // than the reaction delay. The block-broke, inter-block pause, and
        // reaction countdowns above still run, so they overlap the travel
        // instead of stacking after it. A HOLD already in progress (returned at
        // step 7) is unaffected.
        if (!crosshairOnTarget) {
            return BreakAction.WAIT;
        }

        // 9. Engage decision.
        boolean penalizedAirborne = tier != BreakTier.INSTANT && !onGround;
        if (penalizedAirborne && !allowAirborneBreak && cfg.maxAirborneWaitTicks() > 0) {
            phase = Phase.AIRBORNE_WAIT;
            counter = cfg.maxAirborneWaitTicks();
            return BreakAction.WAIT;
        }
        if (tier == BreakTier.MULTI_TICK || penalizedAirborne) {
            phase = Phase.BREAKING;
            return BreakAction.HOLD;
        }
        // INSTANT (any) or INSTANT_GROUND_ONLY while grounded → a single tap.
        phase = Phase.TAP_SETTLE;
        counter = Math.max(1, cfg.tapSettleTicks());
        return BreakAction.TAP;
    }
}
