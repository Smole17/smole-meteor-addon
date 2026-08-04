package ru.smole.addon.feature.superminer.runtime;

import java.util.Arrays;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

import meteordevelopment.meteorclient.utils.player.ChatUtils;
import net.minecraft.client.MinecraftClient;
import net.minecraft.registry.Registries;
import net.minecraft.util.math.BlockPos;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.feature.superminer.BreakBlocker;
import ru.smole.addon.feature.superminer.BreakGatePolicy;
import ru.smole.addon.feature.superminer.MineGate;
import ru.smole.addon.feature.superminer.MineMode;
import ru.smole.addon.feature.superminer.MinerState;
import ru.smole.addon.feature.superminer.WalkBranch;

/**
 * The per-second throughput and stall readout, and the counters that feed it.
 *
 * <p>Deliberately a shared mutable counter bag rather than a tidy API: the
 * mining driver, the rotation driver and the tick loop all record into the same
 * window, and routing each increment through a method would add a call per tick
 * per counter for no gain. The counters are only ever written behind
 * {@code cfg.diagnostics}, so the whole thing is inert when the setting is off.
 *
 * <p>The one line it prints is built to discriminate the flat-vs-dig-down
 * throughput gap: down/flat BPS split, eased head-turns per broken block,
 * crosshair-arrival stall ticks, the MINING/WALKING/IDLE split plus state flips,
 * walk-past-reachable count, and the two censuses — {@link BreakGatePolicy} for
 * why nothing broke, {@link WalkBranch} for what the walking ticks actually did.
 * Without those a "W20 at 0.0 BPS" window is unreadable: a legitimate trek, a
 * frozen mine-hold and a body wedged against a wall all render identically.
 *
 * <p>{@link #blockedSinceBreak} is the same break-gate census but running since
 * the last real break and NOT gated on the setting. That is what the "Not
 * mining" Discord alert carries, and that alert has to name the gate on the
 * session where the bug happens — nobody can transcribe a chat line from a
 * machine they walked away from.
 */
public final class MinerDiagnostics {

    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final MinerSettings cfg;
    private final DescentGovernor descent;
    private final MinerExclusions exclusions;
    private final Supplier<MinerState> state;
    private final IntSupplier layerTrekTicks;
    /** The band readout, formatted by its owner. @see LayerPlanner#statusToken */
    private final Supplier<String> layerStatus;

    private long winStartMs = 0;
    private MinerState lastState = null;

    public int brokeDown = 0, brokeFlat = 0;   // blocks broken below feet vs at/above
    public int miningTicks = 0, walkingTicks = 0, idleTicks = 0;
    public int stateFlips = 0;                 // MINING<->WALKING<->IDLE transitions
    public int stallTicks = 0;                 // MINING ticks the break gate waited on crosshair arrival
    public int transitions = 0;                // scheduleTransition (eased head-turn) calls
    public int snaps = 0;                      // of those, small-turn snap-throughs
    public int candSum = 0;                    // sum of in-range candidate counts over mining ticks
    public int cappedTicks = 0;                // ticks the depth cap actively refused the floor
    public int dwellTicks = 0;                 // ticks the layer dwell held the floor
    public int walkPastReachable = 0;          // times mine-vs-walk chose WALK with a reachable block present
    public int fwdTicks = 0;                   // MINING ticks the creep-into-wall pressed forward
    public int stuckExcluded = 0;              // unbreakable blocks excluded this window
    public int frontDrillTicks = 0;            // MINING ticks the front-drill preemption supplied the aim
    public int reseeds = 0;                    // mid-episode sweep-face re-seeds (stale-face re-aims)
    // The worth veto, printed as "turn <refused>/<rescued>". Refused = the miner
    // walked away from the face; rescued = pick() vetoed its winner but the wider
    // fallback re-aim found something acceptable anyway, so nothing was abandoned.
    // The split is the point: a floor set too high for the pick path alone still
    // reads `turn 0` on the refusal count, which is the exact ambiguity — "the rule
    // never fires" against "it fires constantly and is caught" — this token exists
    // to remove.
    public int turnRefusals = 0;               // passes refused as not worth the head-turn
    public int turnVetoRescued = 0;            // ...of those vetoes, the ones the fallback re-aim saved
    public int latchTicks = 0;                 // MINING ticks the vanilla attack-cooldown latch forced the key up
    public int noBlockTargetTicks = 0;         // MINING ticks the key was held but vanilla's crosshair was not a block

    /** Failsafe readout, written by the module each tick rather than derived here:
     *  the layer is constructed after this class and is nullable. */
    public String failsafeToken = "off";

    /** Step-up hops actually taken this window, and ticks a hop was wanted at a face
     *  too tall to mount. Both halves are needed: "0 refused" alone cannot tell a
     *  bot that stopped attempting the impossible climb from one that stopped
     *  walking into faces at all, and "hops taken 0" alone cannot tell a fix from a
     *  jump that got gated off entirely. The offender names the face — the report
     *  this token exists for is "it tries to jump onto 2 blocks", and the honest
     *  answer to it is a rise, printed. */
    public int hopsTaken = 0;
    public int hopsRefused = 0;
    public String hopBlockId = null;
    public int hopDx, hopDy, hopDz;

    public int pinFires = 0;                   // body-pin watchdog fires this window
    /** The block the body was last pinned against, and where it sits relative to the
     *  feet. The whole point of the pin watchdog is that a pinned miner looks healthy
     *  on every other counter, so the offender has to be named or the next session's
     *  log says nothing more than this one did. */
    public String pinBlockId = null;
    public int pinDx, pinDy, pinDz;

    /** Per-reason census of sweep ticks that made no break progress. */
    public final int[] blocked = new int[BreakBlocker.values().length];
    /** The block the whitelist gate last tripped over, and where it sits relative
     *  to the feet. The census names the gate; this names the cause. */
    public String wlBlockId = null;
    public int wlDx, wlDy, wlDz;

    /** Per-reason census of why a walk/idle tick did not hand back to MINING. */
    private final int[] mineGate = new int[MineGate.values().length];
    /** One gate per tick, for the same reason {@link #walkBranchTaken} exists: a
     *  walking tick can re-enter the decision, and counting each re-entry would
     *  inflate the census past the tick count. */
    private boolean mineGateTaken = false;
    /** The reachable block {@link MineGate#NO_CANDIDATE} last tripped over, which
     *  filter refused it, and where it sits relative to the feet. The census names
     *  the disagreement; this names its cause. */
    public String gateBlockId = null;
    public int gateDx, gateDy, gateDz;

    /** WALKING/RETURNING ticks the body did not move horizontally. Separates "a
     *  legitimate trek" from "standing on the stand spot running out the
     *  no-progress clock" — {@code wlk dir 20} renders both identically. */
    public int walkFrozenTicks = 0;
    private double lastWalkX = Double.NaN, lastWalkZ = Double.NaN;
    /** (0.02 blocks)^2 — below this a walking tick went nowhere. */
    private static final double WALK_FROZEN_EPS_SQ = 0.0004;

    /** Per-branch census of what each WALKING tick actually did. */
    private final int[] walkBranch = new int[WalkBranch.values().length];
    /** One branch per tick: the first one the tick commits to. The walking tick can
     *  be re-entered within a tick, and counting each re-entry would inflate the
     *  census past the W tick count and hide which branch actually drove the body. */
    private boolean walkBranchTaken = false;

    /** Break-gate census since the last real break; ungated, for the stuck alert. */
    public final int[] blockedSinceBreak = new int[BreakBlocker.values().length];

    public MinerDiagnostics(MinerSettings cfg, DescentGovernor descent, MinerExclusions exclusions,
                            Supplier<MinerState> state, IntSupplier layerTrekTicks,
                            Supplier<String> layerStatus) {
        this.cfg = cfg;
        this.descent = descent;
        this.exclusions = exclusions;
        this.state = state;
        this.layerTrekTicks = layerTrekTicks;
        this.layerStatus = layerStatus;
    }

    public void reset() {
        winStartMs = 0; // re-sync the window on (re)activation
        lastState = null;
        clearWindow();
        // The walk-branch census was added after the original reset block and never
        // joined it, so its counts leaked across a deactivate/activate boundary into
        // the first window.
        Arrays.fill(walkBranch, 0);
        Arrays.fill(mineGate, 0);
        Arrays.fill(blockedSinceBreak, 0);
        lastWalkX = lastWalkZ = Double.NaN;
    }

    public boolean enabled() {
        return cfg.diagnostics.get();
    }

    /**
     * One line of the settings that decide which code paths are even live, logged
     * on every activation.
     *
     * <p>Every SuperMiner diagnosis so far has begun by inferring the config from
     * the behaviour — "{@code depth off} means area mode or the cap is zero",
     * "{@code fwd 0%} might mean the mode is not Sweep" — because the per-second
     * line reports what happened but never under which rules. Those inferences are
     * ambiguous by construction and cost a round trip each. This is the whole
     * decision surface in one line, so the next log answers it outright.
     *
     * <p>Goes to the log at INFO and not through {@code debug}: a Minecraft client
     * logs at INFO, so a debug line is an invisible line. It also goes to chat only
     * when the diagnostics setting is on, since that is the switch the user already
     * uses to ask for readouts.
     */
    public void logConfig() {
        String line = String.format(
            "[SM cfg] mode %s | area %s (layer %s h%d t2b %s clear %d%%) | range %.1f near %.1f | "
                + "maxDepth %d dwell %d | rotate %s pitch %.0f..%.0f | "
                + "path %s autoWalk %s jump %s sprint %s | pauseWhileMoving %s creep %s sneak %s | "
                + "list %s (wl %d bl %d) | onlyPickaxe %s | returnToArea %s",
            cfg.mineMode.get(), cfg.useArea.get(), cfg.layerMining.get(), cfg.layerHeight.get(),
            cfg.topToBottom.get(), cfg.layerClearPercent.get(), cfg.range.get(), cfg.nearMassGate(),
            cfg.maxDescentDepth.get(), cfg.layerDwellTicks.get(),
            cfg.rotate.get(), cfg.minPitch.get(), cfg.maxPitch.get(),
            cfg.usePathfinder.get(), cfg.autoWalk.get(), cfg.allowJump.get(), cfg.allowSprint.get(),
            cfg.pauseMiningWhileMoving.get(), cfg.creepIntoWall.get(), cfg.useSneak.get(),
            cfg.listMode.get(), cfg.whitelist.get().size(), cfg.blacklist.get().size(),
            cfg.onlyPickaxe.get(), cfg.returnToArea.get());
        SmoleAddon.LOG.info(line);
        if (enabled()) ChatUtils.info(line);
    }

    /** Called on every real break: whatever gated the sweep before now is history,
     *  and carrying it into the next stall's alert would blame the wrong gate. */
    public void onBlockBroke(boolean belowFeet) {
        Arrays.fill(blockedSinceBreak, 0);
        if (!enabled()) return;
        if (belowFeet) brokeDown++; else brokeFlat++;
    }

    /** A step-up hop left the ground this tick. */
    public void hopTaken() {
        if (!enabled()) return;
        hopsTaken++;
    }

    /**
     * A hop was wanted this tick and the face was too tall to mount. Names the
     * offending block, so the next session's log says which face rather than only
     * how often.
     */
    public void hopRefused(BlockPos face) {
        if (!enabled()) return;
        hopsRefused++;
        if (face == null || mc.world == null || mc.player == null) return;
        BlockPos feet = mc.player.getBlockPos();
        hopBlockId = Registries.BLOCK.getId(mc.world.getBlockState(face).getBlock()).toString();
        hopDx = face.getX() - feet.getX();
        hopDy = face.getY() - feet.getY();
        hopDz = face.getZ() - feet.getZ();
    }

    /** Record what this walking tick did; the first call each tick wins. */
    public void walkBranch(WalkBranch branch) {
        if (!enabled() || walkBranchTaken) return;
        walkBranchTaken = true;
        walkBranch[branch.ordinal()]++;
    }

    /**
     * Record why this tick's mine-vs-walk decision point did not enter MINING;
     * the first call each tick wins.
     *
     * @param offender the reachable block the decision was made about, or null
     * @param veto     {@link TargetSelector#candidateVeto} for that block — only
     *                 meaningful for {@link MineGate#NO_CANDIDATE}, and only asked
     *                 for there, since it costs a raycast
     */
    public void mineGate(MineGate gate, BlockPos offender, String veto) {
        if (!enabled() || mineGateTaken) return;
        mineGateTaken = true;
        mineGate[gate.ordinal()]++;
        if (gate != MineGate.NO_CANDIDATE || offender == null
                || mc.world == null || mc.player == null) {
            return;
        }
        BlockPos feet = mc.player.getBlockPos();
        gateBlockId = Registries.BLOCK.getId(mc.world.getBlockState(offender).getBlock())
            + " " + veto;
        gateDx = offender.getX() - feet.getX();
        gateDy = offender.getY() - feet.getY();
        gateDz = offender.getZ() - feet.getZ();
    }

    /** Re-arm the once-per-tick census latches. */
    public void startTick() {
        walkBranchTaken = false;
        mineGateTaken = false;
    }

    public void tick() {
        if (!enabled()) { lastState = state.get(); return; }
        long now = MinerClock.nowMs();
        if (winStartMs == 0) winStartMs = now;

        switch (state.get()) {
            case MINING -> miningTicks++;
            case WALKING, RETURNING -> {
                walkingTicks++;
                if (mc.player != null) {
                    double dx = mc.player.getX() - lastWalkX;
                    double dz = mc.player.getZ() - lastWalkZ;
                    // NaN on the very first tick compares false, which is the wanted
                    // answer: there is nothing to measure against yet.
                    if (dx * dx + dz * dz < WALK_FROZEN_EPS_SQ) walkFrozenTicks++;
                }
            }
            case IDLE -> idleTicks++;
        }
        // Anchored every tick, not only on walking ticks: a stale anchor left over
        // from the previous walk run would read the first tick of the next one as
        // movement however frozen the body actually is.
        if (mc.player != null) {
            lastWalkX = mc.player.getX();
            lastWalkZ = mc.player.getZ();
        }
        if (lastState != null && lastState != state.get()) stateFlips++;
        lastState = state.get();
        if (descent.capped()) cappedTicks++;
        if (descent.dwelling()) dwellTicks++;

        long elapsed = now - winStartMs;
        if (elapsed < 1000) return;

        int broke = brokeDown + brokeFlat;
        double bps = broke * 1000.0 / elapsed;
        double easesPerBlock = broke > 0 ? (double) transitions / broke : 0.0;
        double avgCand = miningTicks > 0 ? (double) candSum / miningTicks : 0.0;
        int fwdPct = miningTicks > 0 ? fwdTicks * 100 / miningTicks : 0;
        int frontPct = miningTicks > 0 ? frontDrillTicks * 100 / miningTicks : 0;
        // Depth-cap readout: "layers-below-top / cap c<pct>", where pct is the share
        // of the window the cap actually refused the floor. Both halves are needed:
        // the depth alone cannot tell a depth past the cap that the starvation valve
        // legitimately opened (c0%) from one the cap failed to bind (c high). "off"
        // when the cap does not apply (area mode or disabled), so the log never
        // shows a meaningless depth for a cap that isn't governing.
        boolean capOn = cfg.mineMode.get() == MineMode.Sweep && !cfg.useArea.get()
            && cfg.maxDescentDepth.get() > 0;
        int winTicks = miningTicks + walkingTicks + idleTicks;
        int capPct = winTicks > 0 ? cappedTicks * 100 / winTicks : 0;
        String depthStr = (capOn && descent.cycleTopY() != Integer.MIN_VALUE && mc.player != null)
            ? (descent.cycleTopY() - mc.player.getBlockPos().getY()) + "/" + cfg.maxDescentDepth.get()
                + " c" + capPct + "%"
            : "off";
        // Layer-dwell readout: "<age>/<dwell> dw<pct>%" — how long the current layer
        // has been worked, the configured dwell, and the share of the window the
        // floor was actually held shut. The cap says how deep; this says how fast,
        // and the pair is what makes a runaway depth readable: depth climbing with
        // dw0% is the brake never engaging, depth climbing with dw high would mean
        // something is mining the floor behind it.
        int dwellSet = cfg.layerDwellTicks.get();
        String dwellStr = (cfg.mineMode.get() == MineMode.Sweep && !cfg.useArea.get() && dwellSet > 0)
            ? Math.min(descent.layerAgeTicks(), dwellSet) + "/" + dwellSet
                + " dw" + (winTicks > 0 ? dwellTicks * 100 / winTicks : 0) + "%"
            : "off";
        // Band readout: index/total, how much of the band is gone against the
        // threshold that would let it go, and how many bands have been written off.
        // "wait" is the one that matters most in a silent log — it separates a miner
        // deliberately idle at a worked-out mine from a wedged one.
        String layerStr = layerStatus.get();
        // Break-gate census: every sweep tick that made no progress, by reason.
        // Only non-zero blockers are listed (the line is already chat-width), and
        // "-" means the sweep was never gated this window — which itself rules the
        // whole class of "head sweeps, nothing breaks" bugs out for that second.
        String blkStr = BreakGatePolicy.census(blocked)
            + BreakGatePolicy.offenderTag(wlBlockId, wlDx, wlDy, wlDz);
        String wlkStr = WalkBranch.census(walkBranch);
        // Body-pin readout: how many times the creep held the body forward for a
        // whole window without it moving, and what it was leaning on. "fwd 100%"
        // with a healthy BPS reads as perfect health on every other token in this
        // line; this is the one that separates "eating into a face" from "pressed
        // against something it will never break, mining the mass beside it".
        String pinStr = pinFires + BreakGatePolicy.offenderTag(pinBlockId, pinDx, pinDy, pinDz);
        // Why the miner was walking at all, and whether it got anywhere while doing
        // it. `wlk` says what the tick did; these two say why it had to and what it
        // achieved — the pair that tells a legitimate trek from a stand-spot vigil
        // waiting out the no-progress clock. See MineGate.
        String gateStr = MineGate.census(mineGate)
            + BreakGatePolicy.offenderTag(gateBlockId, gateDx, gateDy, gateDz);
        // Climb readout: hops taken / hops refused as unmountable, plus the last face
        // that refused one. The reported bug was jumping at things a vanilla jump can
        // never clear, and a jump key is invisible in every other counter on this line
        // — a bounce at a wall and a legitimate trek both render as walking ticks.
        String hopStr = hopsTaken + "/" + hopsRefused
            + BreakGatePolicy.offenderTag(hopBlockId, hopDx, hopDy, hopDz);
        ChatUtils.info("[SM diag %.1fs] %.1f BPS (down %d / flat %d) | eases/blk %.1f snap %d/%d | "
                + "stall %d | state M%d W%d I%d flips %d | fwd %d%% front %d%% reseed %d turn %d/%d depth %s "
                + "| dwell %s | layer %s | cand~%.1f | stuck %d/%d | latch %d xtgt %d "
                + "| blk %s | wpr %d trek %d | wlk %s | froze %d | why %s | pin %s | hop %s | fs %s",
            elapsed / 1000.0, bps, brokeDown, brokeFlat, easesPerBlock,
            snaps, transitions,
            stallTicks, miningTicks, walkingTicks, idleTicks,
            stateFlips, fwdPct, frontPct, reseeds, turnRefusals, turnVetoRescued,
            depthStr, dwellStr, layerStr,
            avgCand, stuckExcluded, exclusions.stuckSize(), latchTicks,
            noBlockTargetTicks, blkStr, walkPastReachable, layerTrekTicks.getAsInt(), wlkStr,
            walkFrozenTicks, gateStr, pinStr, hopStr, failsafeToken);

        winStartMs = now;
        clearWindow();
    }

    private void clearWindow() {
        brokeDown = brokeFlat = 0;
        miningTicks = walkingTicks = idleTicks = 0;
        stateFlips = stallTicks = transitions = snaps = 0;
        candSum = walkPastReachable = fwdTicks = 0;
        stuckExcluded = frontDrillTicks = reseeds = turnRefusals = turnVetoRescued = 0;
        latchTicks = noBlockTargetTicks = cappedTicks = 0;
        dwellTicks = pinFires = 0;
        walkFrozenTicks = 0;
        hopsTaken = hopsRefused = 0;
        wlBlockId = null;
        pinBlockId = null;
        gateBlockId = null;
        hopBlockId = null;
        Arrays.fill(blocked, 0);
        Arrays.fill(walkBranch, 0);
        Arrays.fill(mineGate, 0);
    }
}
