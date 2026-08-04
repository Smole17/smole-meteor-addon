package ru.smole.addon.feature.superminer.runtime;

import meteordevelopment.meteorclient.utils.player.ChatUtils;
import net.minecraft.client.MinecraftClient;
import net.minecraft.registry.Registries;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.feature.superminer.*;

import java.util.*;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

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
    /** Distinct horizontal columns (dx,dz off the feet) broken this window, and the
     *  height census of those breaks. Together they name the SHAPE of the hole:
     *  a 1x2 bore reads as roughly one column per block advanced with every break in
     *  the {@code 0} and {@code +1} buckets and none in {@code -1} or {@code +2}, while
     *  a worked face spreads across many columns and all four buckets. This is the
     *  readout the 2026-08-04 corridor report had to be diagnosed WITHOUT. */
    public final Set<Long> shapeColumns = new HashSet<>();
    public final int[] shapeDy = new int[4];   // [below, feet, +1, +2 and up]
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
    /** The last refusal's own arithmetic: how many blocks the pass the miner walked
     *  away from would have harvested, and how far the head would have had to swing
     *  for them. The counts above say the veto fired; only these two say whether it
     *  was RIGHT to. A refusal at one block and forty degrees is the rule working; the
     *  same refusal at six blocks and ten degrees is a floor sized wrong, and nothing
     *  else on this line can tell those apart. Written at the refusal, so it costs one
     *  pool walk per escape rather than one per tick. */
    public float turnRefusedHarvest = 0f;
    public float turnRefusedAngle = 0f;
    /** Ticks the turn-worth veto was suspended because the last refusal could not be paid
     *  for by walking (see TurnVetoFuse) — either no denser face was on offer when it was
     *  made, or the escape it bought failed to move the body. The counters above cannot
     *  show this on their own: a fuse doing its job SUPPRESSES refusals, so a healthy
     *  `turn 0/0` and a veto held off all window read identically. Sustained non-zero here
     *  means the miner is repeatedly refusing passes it then has to take anyway — a floor
     *  sized wrong for the geometry, not a livelock.
     *
     *  <p>Since 2026-08-04 an `off` can begin on the refusal tick itself rather than six
     *  ticks into an escape, so `turn 1/0 … off1` is the healthy reading of a refusal with
     *  nowhere better to go: fired, priced, taken anyway, no walking excursion. It is the
     *  ABSENCE of `off` next to a large `why wedge` census that means a real escape ran. */
    public int turnVetoOffTicks = 0;
    /** Ticks the veto withheld the head-turn and the miner mined on where it stood.
     *  Before 2026-08-04 these ticks stood down entirely and were censused NOWHERE —
     *  they showed up in the MINING tick count and in no other token, which is why a
     *  window could read `M21 / wl 9` and produce five breaks with seven ticks
     *  unaccounted for. See MinerStateMachine#parkHeadKeepMining. */
    public int turnParkTicks = 0;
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

    /**
     * The block the sweep last committed to, where it sits relative to the feet, and
     * how far the LIVE head is from the angle that aim commanded.
     *
     * <p>The line censused every reason a break did not happen and never once named
     * what the head was trying to look at, which is why the 2026-08-04 freeze could
     * not be read off a log at all. {@code blk wl 20 <… @ +2,+3,+0>} says the
     * crosshair is resting on mass the miner may not break; it cannot say whether
     * that block IS the target (the gate and the scan disagree about one block) or
     * whether the head simply is not where the aim asked (an aim that cannot be
     * flown). Those want opposite fixes, and the pair below decides between them:
     * {@code off} near zero means the head arrived and the aim itself is pointing at
     * the wrong mass; {@code off} large and not shrinking means the aim is fine and
     * something is refusing to fly it.
     *
     * <p>{@code col} marks an aim in the player's OWN column, where
     * {@link ru.smole.addon.feature.superminer.AimConditioningPolicy} is entitled to
     * throw the bearing away — so `col` next to a large, static `off` is that
     * discard, caught in the act.
     */
    public String aimBlockId = null;
    public int aimDx, aimDy, aimDz;
    public float aimOffDeg = 0f;
    public boolean aimOwnColumn = false;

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
    /**
     * Every block TYPE the whitelist gate tripped over this window, by tick count.
     *
     * <p>The single last-offender tag above answers "which block" and keeps only the
     * last one, so it cannot say whether the gate is tripping over one type or over a
     * whole palette. Usually the answer is the mine's server-protected rim — the
     * WorldGuard-held frame and decoration — in which case the refusal is right and
     * this count is an AIM measurement: the share of the sweep's travel spent with the
     * crosshair on mass that can never break. Falling, it means the head is keeping to
     * the workable face. See {@link BreakGatePolicy#typeTally} for the other reading.
     */
    public final Map<String, Integer> wlTypes = new HashMap<>();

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

    /**
     * Head travel this window, in degrees — measured exactly the way
     * {@link ManualObserver} measures the human's, so the two lines are directly
     * comparable: {@code hypot(wrapped yaw delta, pitch delta)} summed per tick.
     *
     * <p>The observe line has always printed the player's number and this line never
     * printed the bot's, so the single comparison the sweep is tuned on — {@code
     * sweep-speed} against the ~450-550 deg/s a human sustains for 20 BPS — could not
     * be made from a log at all. It is not the setting read back either: the head only
     * travels at sweep-speed while a pass is gliding, so a bot that spends its ticks
     * arriving, re-picking and parking reads far below its own setting, and that gap
     * is the measurement.
     */
    private double headTravelDeg = 0;
    private float lastYaw = 0, lastPitch = 0;
    private boolean haveLastLook = false;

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
        // Same reason the walk anchor is dropped: a look anchor left over from before
        // a deactivate/activate (or a teleport) would charge the whole discontinuity
        // to the first tick of the new window as head travel.
        haveLastLook = false;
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
        // Handed through as an ARGUMENT, never as the format. Meteor's ChatUtils
        // runs whatever it is given through String.format, so an already-formatted
        // line is formatted a second time — and this one carries a literal percent
        // sign (the layer-clear percent), which the second pass reads as a
        // conversion and throws UnknownFormatConversionException on, out of
        // onActivate, before the module has done anything.
        if (enabled()) ChatUtils.info("%s", line);
    }

    /** Called on every real break: whatever gated the sweep before now is history,
     *  and carrying it into the next stall's alert would blame the wrong gate.
     *
     *  <p>Offsets are the broken block relative to the FEET, and they feed the `shape`
     *  census — see {@link #shapeColumns}. */
    public void onBlockBroke(int dx, int dy, int dz) {
        Arrays.fill(blockedSinceBreak, 0);
        if (!enabled()) return;
        if (dy < 0) brokeDown++; else brokeFlat++;

        // Excavation shape. Every other token on this line describes a DECISION; none of
        // them describes the hole those decisions actually dig, which is what the field
        // reports are always about ("копает туннели в 1 слой"). Diagnosing that once cost
        // a whole session of reading source against a log, because the shape had to be
        // inferred from `fwd`, `front` and the state census rather than read off.
        shapeColumns.add((((long) dx) << 32) ^ (dz & 0xffffffffL));
        shapeDy[dy < 0 ? 0 : dy >= 2 ? 3 : dy + 1]++;   // below | feet | +1 | +2 and up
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
            float y = mc.player.getYaw(), p = mc.player.getPitch();
            if (haveLastLook) {
                headTravelDeg += Math.hypot(MathHelper.wrapDegrees(y - lastYaw), p - lastPitch);
            }
            lastYaw = y;
            lastPitch = p;
            haveLastLook = true;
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
        // "off" ALONE IS NOT A READOUT. Both brakes stand down for three unrelated
        // reasons, and for hours this line printed the same bare "off" for all of them
        // while the miner bored to the bottom of the box: the reader could not tell a
        // brake the operator had disabled from one the code had silently exempted
        // (use-area without layer-mining fell through every vertical control at once —
        // see VerticalBoundsPolicy). Naming the reason is what turns "the brake is not
        // engaging" into a diagnosis instead of a question.
        boolean bandGoverns = cfg.feetBandGoverns();
        boolean capOn = bandGoverns && cfg.maxDescentDepth.get() > 0;
        int winTicks = miningTicks + walkingTicks + idleTicks;
        int capPct = winTicks > 0 ? cappedTicks * 100 / winTicks : 0;
        String depthStr = (capOn && descent.cycleTopY() != Integer.MIN_VALUE && mc.player != null)
            ? (descent.cycleTopY() - mc.player.getBlockPos().getY()) + "/" + cfg.maxDescentDepth.get()
                + " c" + capPct + "%"
            : offReason(bandGoverns, cfg.maxDescentDepth.get());
        // Layer-dwell readout: "<age>/<dwell> dw<pct>%" — how long the current layer
        // has been worked, the configured dwell, and the share of the window the
        // floor was actually held shut. The cap says how deep; this says how fast,
        // and the pair is what makes a runaway depth readable: depth climbing with
        // dw0% is the brake never engaging, depth climbing with dw high would mean
        // something is mining the floor behind it.
        int dwellSet = cfg.layerDwellTicks.get();
        String dwellStr = (bandGoverns && dwellSet > 0)
            ? Math.min(descent.layerAgeTicks(), dwellSet) + "/" + dwellSet
                + " dw" + (winTicks > 0 ? dwellTicks * 100 / winTicks : 0) + "%"
            : offReason(bandGoverns, dwellSet);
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
            + BreakGatePolicy.typeTally(wlTypes)
            + BreakGatePolicy.offenderTag(wlBlockId, wlDx, wlDy, wlDz);
        // ...and what the head was TRYING to look at while that gate fired. Read as a
        // pair with `blk`: same block means the gate and the scan disagree about one
        // block, different block means the head is not where the aim asked. See the
        // aim fields for why the line was unreadable without it.
        String aimStr = aimBlockId == null ? "-"
            : BreakGatePolicy.offenderTag(aimBlockId, aimDx, aimDy, aimDz).trim()
                + (aimOwnColumn ? " col" : "") + String.format(" off%.0f", aimOffDeg);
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
        // Turn-economy readout: refused / rescued, and what the last refusal was about.
        // `park` closes the accounting hole: a refusal used to consume ticks that no
        // token on this line counted, so `state M21` never reconciled with the breaks.
        String turnStr = turnRefusals + "/" + turnVetoRescued
            + (turnRefusals > 0
                ? String.format(" <h%.0f a%.0f>", turnRefusedHarvest, turnRefusedAngle)
                : "")
            + (turnVetoOffTicks > 0 ? " off" + turnVetoOffTicks : "")
            + (turnParkTicks > 0 ? " park" + turnParkTicks : "");
        // The shape of the hole, not of the decisions. `col` is distinct horizontal
        // columns broken; the four counts are heights off the feet. A 1x2 bore reads
        // `col ~N dy 0/N/N/0` with N tracking the blocks advanced; a worked face reads
        // many more columns with all four buckets populated.
        String shapeStr = shapeColumns.size() + "col dy " + shapeDy[0] + "/" + shapeDy[1]
            + "/" + shapeDy[2] + "/" + shapeDy[3];
        // The bot's own head speed, in the same units the observe line prints for the
        // human — that pair is the comparison sweep-speed is tuned on.
        double headDegPerSec = headTravelDeg * 1000.0 / elapsed;
        ChatUtils.info("[SM diag %.1fs] %.1f BPS (down %d / flat %d) | eases/blk %.1f snap %d/%d | "
                + "head %.0f deg/s | "
                + "stall %d | state M%d W%d I%d flips %d | shape %s | fwd %d%% front %d%% reseed %d turn %s depth %s "
                + "| dwell %s | layer %s | cand~%.1f | stuck %d/%d | latch %d xtgt %d "
                + "| blk %s | aim %s | wpr %d trek %d | wlk %s | froze %d | why %s | pin %s | hop %s | fs %s",
            elapsed / 1000.0, bps, brokeDown, brokeFlat, easesPerBlock,
            snaps, transitions, headDegPerSec,
            stallTicks, miningTicks, walkingTicks, idleTicks,
            stateFlips, shapeStr, fwdPct, frontPct, reseeds, turnStr,
            depthStr, dwellStr, layerStr,
            avgCand, stuckExcluded, exclusions.stuckSize(), latchTicks,
            noBlockTargetTicks, blkStr, aimStr,
            walkPastReachable, layerTrekTicks.getAsInt(), wlkStr,
            walkFrozenTicks, gateStr, pinStr, hopStr, failsafeToken);

        winStartMs = now;
        clearWindow();
    }

    /**
     * Why a feet-band brake is not reading out — never a bare "off".
     *
     * <p>{@code off:mode} the mine mode is not Sweep; {@code off:layer} the area's own
     * layer bounds govern instead, so the brake is redundant by design;
     * {@code off:cfg} the operator zeroed the setting. Only the middle one is ever the
     * code's own decision, and it is the one that used to be invisible.
     */
    private String offReason(boolean bandGoverns, int setting) {
        if (cfg.mineMode.get() != MineMode.Sweep) return "off:mode";
        if (!bandGoverns) return "off:layer";
        return setting <= 0 ? "off:cfg" : "off";
    }

    private void clearWindow() {
        brokeDown = brokeFlat = 0;
        shapeColumns.clear();
        Arrays.fill(shapeDy, 0);
        miningTicks = walkingTicks = idleTicks = 0;
        stateFlips = stallTicks = transitions = snaps = 0;
        candSum = walkPastReachable = fwdTicks = 0;
        stuckExcluded = frontDrillTicks = reseeds = turnRefusals = turnVetoRescued = 0;
        turnRefusedHarvest = turnRefusedAngle = 0f;
        turnVetoOffTicks = turnParkTicks = 0;
        headTravelDeg = 0;
        latchTicks = noBlockTargetTicks = cappedTicks = 0;
        dwellTicks = pinFires = 0;
        walkFrozenTicks = 0;
        hopsTaken = hopsRefused = 0;
        wlBlockId = null;
        aimBlockId = null;
        aimOffDeg = 0f;
        aimOwnColumn = false;
        wlTypes.clear();
        pinBlockId = null;
        gateBlockId = null;
        hopBlockId = null;
        Arrays.fill(blocked, 0);
        Arrays.fill(walkBranch, 0);
        Arrays.fill(mineGate, 0);
    }
}
