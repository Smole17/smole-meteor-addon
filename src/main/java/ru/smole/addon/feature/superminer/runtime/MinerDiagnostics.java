package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.protocol.DigPacketFilter;
import ru.smole.addon.protocol.FastBreakWatch;
import ru.smole.addon.feature.superminer.*;

import java.util.*;
import java.util.function.Supplier;

public final class MinerDiagnostics {

    private final Minecraft mc = Minecraft.getInstance();
    private final MinerSettings cfg;
    private final DescentGovernor descent;
    private final MinerExclusions exclusions;
    private final Supplier<MinerState> state;

    private long winStartMs = 0;
    private MinerState lastState = null;

    public int brokeDown = 0, brokeFlat = 0;
    // What the tool could do on the blocks actually aimed at, so a low BPS can be read as
    // either "the module is wasting ticks" or "nothing about this tool, this block and this
    // stand-off can go faster". Vanilla breaks at most one block per tick, so the ceiling is
    // 20 / ticks-per-block, and two separate floors sit under ticks-per-block: the ticks
    // the tool needs on the block, and the ticks the head needs to reach the next one. The
    // block pays the higher of the two. See AimCostPolicy#floorTicksPerBlock.
    private double aimFloorSum = 0;
    private int aimFloorN = 0;
    private double aimFloorMin = Double.MAX_VALUE;
    private double aimToolSum = 0;
    private int aimToolN = 0;
    public final Set<Long> shapeColumns = new HashSet<>();
    public final int[] shapeDy = new int[4];
    public int ceilingBreaks = 0;
    public int miningTicks = 0, walkingTicks = 0, idleTicks = 0;
    public int stateFlips = 0;
    public int stallTicks = 0;
    public int transitions = 0;
    public int snaps = 0;
    public int candSum = 0;
    public int scanSizeMin = Integer.MAX_VALUE, scanSizeMax = 0;
    public int idleNoReach = 0, idleNoWalk = 0, idleGated = 0;
    public int wtScanned = -1, wtBuried = 0, wtWalkExcluded = 0, wtStuckExcluded = 0, wtViable = 0;
    public int wtReachProbed = 0, wtReachFailed = 0;
    public int wtHoley = 0;
    public int chainFires = 0, chainLinks = 0, chainPassFallback = 0;
    public int chainCalls = 0, chainNoPool = 0, chainNoRun = 0, chainNoStroke = 0;
    /** ...and the fourth refusal: fewer than two blocks in the pool that the tool takes
     *  in one hit, so there is nothing for a glide-and-cross run to cross. Censused
     *  apart from {@code r} because they want opposite fixes — {@code r} is the
     *  chain-distance setting, {@code g} is the TOOL. A large {@code g} beside a healthy
     *  {@code chain} count is a mine that has stopped one-shotting (a Haste proc lapsing,
     *  a worn tool), and the endpoint is going to the pass metric by design. */
    public int chainNoShot = 0;
    public int faceDrifts = 0;
    public float faceDriftDeg = 0f;
    public int toolSwaps = 0, toolHeld = 0;
    public double glideBudgetDeg = 0, glideSpentDeg = 0;
    public int glideLinks = 0, glideDry = 0, glidePathSum = 0, glidePathN = 0;
    /**
     * The eased retargets — {@code retgt <n> <deg>deg <ms>ms frm<frames>}.
     *
     * <p>{@code n} is how many strokes the sweep declared long enough to ease, {@code deg}
     * and {@code ms} their means, and {@code frm} the driven FRAMES that ran inside one.
     * Read it against {@code hd still/glide/snap}: the whole point of the profile is to move
     * ticks out of the snap bucket, so a healthy {@code n} beside an unchanged snap count is
     * a profile that is not reaching the frames. {@code n 0} on a sparse field means the
     * strokes are landing under {@link SweepRetargetPolicy#MIN_STROKE_DEG} and the threshold
     * is the thing to move, not the profile.
     */
    public int retargets = 0, retargetTicks = 0;
    public double retargetDeg = 0, retargetMs = 0;
    public int pbQueued = 0, pbFired = 0, pbLanded = 0, pbMisjudged = 0;
    /**
     * Ticks the one-window LATCH took from vanilla while the crosshair had a WANTED block.
     *
     * <p><b>Its meaning changed and logs do not compare across that.</b> It used to count the
     * same-tick arbiter's stand-down — every tick a named break was merely QUEUED — and that
     * arbiter is gone, along with the near-seven dead mining ticks a second it cost when the
     * aim gates then refused the queue. What remains is the real constraint:
     * {@code named(N)} and {@code vanilla(N+1)} share a movement window, so a named break
     * that FIRED costs vanilla the following tick. Expect roughly one of these per named
     * fire, not two or three.
     *
     * <p>"Wanted" is {@code BlockScanner.wantedAt}, which is membership of the mine set and
     * not breakability. A block the floor or step brakes are sparing, one the tool only
     * grinds, or one inside vanilla's own post-break delay all still count here — so read
     * this as an upper bound on the work the latch moved, not as blocks forgone.
     */
    public int vanillaStoodDown = 0;
    public int rateHeldTicks = 0;
    public int airGrindHeldTicks = 0;
    /**
     * The named break's aim refusals — {@code cone%d[%d/%d/%d/%d]} and {@code set%d}.
     *
     * <p><b>Their denominator changed with the Post split and logs do not compare across
     * it.</b> All three of {@code coneBuckets}, {@code pbSkipCone} and {@code pbSkipSettle}
     * used to be evaluated for every tick that had a target, ahead of every other refusal.
     * The aim gates now live in {@code PositionBreaker.drain()}, which runs only after full
     * eligibility AND queueing, so these are per-QUEUED-tick: both counters fall by roughly
     * the refusal rate, and the histogram's population is the off-axis angle of the breaks
     * that got as far as the aim, not of every candidate. Do not read them against a log
     * taken before this branch.
     */
    public int pbSkipCone = 0;
    public int pbSkipSettle = 0;
    public final int[] brokeAim = new int[4];
    public final int[] brokeAimNamed = new int[4];

    public int brokeNamed = 0;

    public void recordBreakAim(double offAxisDeg, boolean named) {
        int i = offAxisDeg < 10 ? 0 : offAxisDeg < 25 ? 1 : offAxisDeg < 45 ? 2 : 3;
        brokeAim[i]++;
        if (named) {
            brokeNamed++;
            brokeAimNamed[i]++;
        }
    }
    public int ascLadderTicks = 0;
    public final int[] coneBuckets = new int[4];
    public int dismountTicks = 0;
    public int pbSkipWanted = 0, pbSkipReach = 0, pbSkipGrindBlock = 0,
        pbSkipGrindInFlight = 0, pbSkipCooling = 0, pbSkipRate = 0,
        pbNoTarget = 0;
    public String steepestAimSrc = null;
    public float steepestAimPitch = -999f;
    public int cappedTicks = 0;
    public int dwellTicks = 0;
    public int walkHoldTicks = 0;
    /**
     * Ticks the BODY's own pace refused the step down — {@code DescentGovernor#stepDwelling}.
     *
     * <p>Printed as {@code st<pct>%} beside {@code dw}/{@code wh}, and it is the token the
     * 2026-08-22 report had to be diagnosed without. The three brakes already on this line
     * all govern the sinking COLUMN, and the body had stopped using the column: the session
     * read {@code c100% wh100%} while walking down a layer every few seconds, which renders
     * identically to a body held perfectly still. {@code st} climbing while depth holds is
     * this brake working; {@code st0%} beside a falling {@code dY} is it not engaging, and
     * the {@code asc m<up>/<here>/<down>} token then says why — {@code here <= down} releases
     * it by design.
     */
    public int stepHoldTicks = 0;
    public int walkPastReachable = 0;
    public int approachHolds = 0;
    public int doorsBroke = 0;
    public int doorMissTicks = 0;
    public String doorBlockId = null;
    public int doorDx, doorDy, doorDz;
    public int fwdTicks = 0;
    /**
     * The share of {@code fwd} that was the sparse-field approach rather than the wall creep
     * — printed as {@code close<pct>%} beside it.
     *
     * <p>Kept apart from {@code fwd} because the two answer different questions and want
     * opposite fixes. {@code fwd} high with {@code close} at zero is the dense mine working
     * as it always did. {@code close} carrying most of {@code fwd} is the body walking a
     * scattered field, which is the case that used to read {@code fwd 0%} beside a head at
     * 250 deg/s. {@code close 0%} on a field the seat says is sparse means
     * {@code MiningApproachPolicy} is refusing — the mass is over {@code THIN_MASS}, or the
     * target is already inside the rolled hold distance — or the ledge and drop gates are
     * holding it, which {@code ledge} and {@code hole} will NOT show: those two count the
     * wall creep only and were deliberately left counting what they have always counted.
     */
    public int closeInTicks = 0;
    public int roofTicks = 0;
    public int ledgeHolds = 0;
    public int deepDropHolds = 0;
    public String ascState = "off";
    public String roofState = CeilingStancePolicy.OFF_AIM;
    public int shelfColumns = 0, shelfOwnBlocks = 0;
    public double shelfAltDist = -1.0;

    public void ceilingShelf(int columns, int ownBlocks, double altDist) {
        if (!enabled()) return;
        shelfColumns = columns;
        shelfOwnBlocks = ownBlocks;
        shelfAltDist = altDist;
    }
    public int ascClimbs = 0;
    public int ascAbandons = 0;
    public int ascMassUp = 0, ascMassHere = 0, ascMassDown = 0;
    public int headStillTicks = 0, headGlideTicks = 0, headSnapTicks = 0;
    public double breakDistSum = 0;
    public int breakDistN = 0;
    public int jumpTicks = 0;
    public double windowStartY = Double.NaN, windowEndY = Double.NaN;
    public double yMin = 0, yMax = 0;
    public int airTicks = 0, takeoffs = 0;
    public boolean wasOnGround = true;
    public double travelled = 0;
    public double unwrappedYaw = 0, yawMin = 0, yawMax = 0;
    public float pitchMin = 0, pitchMax = 0;
    public boolean havePitchRange = false;
    public DeadAimPolicy deadAim = null;
    public static final double HEAD_STILL_DEG = 1.0, HEAD_SNAP_DEG = 15.0;
    public int stuckExcluded = 0;
    public int aimStallExcluded = 0;
    public int frontDrillTicks = 0;
    public int commitTicks = 0;
    public int reseeds = 0;
    public int turnRefusals = 0;
    public int turnVetoRescued = 0;
    public float turnRefusedHarvest = 0f;
    public float turnRefusedAngle = 0f;
    public int turnVetoOffTicks = 0;
    public int turnParkTicks = 0;
    public int strandedEscapeTicks = 0, crumbParkTicks = 0;
    public int strandClimbTicks = 0, strandWalkTicks = 0, strandDigTicks = 0, strandStuckTicks = 0;
    public int strandFutileTicks = 0;
    public boolean strandDestScan = false;
    public int paceHolds = 0, paceHoldTicks = 0;
    public String volProfile = null;
    public int descUpper = -1, descLevel = 0, descNowTicks = 0, descLeftoverCap = 0;
    public double strandAnchorDist = -1;
    public boolean strandStalled = false;
    public int aimxSeen = 0, aimxStuck = 0, aimxStance = 0, aimxStep = 0, aimxRange = 0,
               aimxGate = 0, aimxAir = 0, aimxHard = 0, aimxTool = 0, aimxAcc = 0,
               aimxVis = 0, aimxTicks = 0;
    public int ladderArrestTicks = 0;
    public int routeFires = 0, routeLinks = 0;
    public int latchTicks = 0;
    public int noBlockTargetTicks = 0;

    public String failsafeToken = "off";

    public int hopsTaken = 0;
    public int hopsRefused = 0;
    public String hopBlockId = null;
    public int hopDx, hopDy, hopDz;

    public String aimBlockId = null;
    public int aimDx, aimDy, aimDz;
    public float aimOffDeg = 0f;
    public boolean aimOwnColumn = false;

    public int pinFires = 0;
    public String pinBlockId = null;
    public int pinDx, pinDy, pinDz;

    public int progressAborts = 0;
    public float progressLostBlocks = 0f;

    public int airborneBreakTicks = 0;

    public final int[] blocked = new int[BreakBlocker.values().length];
    public String wlBlockId = null;
    public int wlDx, wlDy, wlDz;
    public final Map<String, Integer> wlTypes = new HashMap<>();

    public final Map<String, Integer> gbTypes = new HashMap<>();

    private final int[] mineGate = new int[MineGate.values().length];
    private boolean mineGateTaken = false;
    public String gateBlockId = null;
    public int gateDx, gateDy, gateDz;

    public int cursorGrabs = 0;

    public int walkFrozenTicks = 0;
    private double lastWalkX = Double.NaN, lastWalkZ = Double.NaN;
    private static final double WALK_FROZEN_EPS_SQ = 0.0004;

    private double headTravelDeg = 0;
    private float lastYaw = 0, lastPitch = 0;
    private boolean haveLastLook = false;

    private final int[] walkBranch = new int[WalkBranch.values().length];
    private boolean walkBranchTaken = false;

    public final int[] blockedSinceBreak = new int[BreakBlocker.values().length];

    public MinerDiagnostics(MinerSettings cfg, DescentGovernor descent, MinerExclusions exclusions,
                            Supplier<MinerState> state) {
        this.cfg = cfg;
        this.descent = descent;
        this.exclusions = exclusions;
        this.state = state;
    }

    public void reset() {
        winStartMs = 0;
        lastState = null;
        clearWindow();
        Arrays.fill(walkBranch, 0);
        Arrays.fill(mineGate, 0);
        Arrays.fill(blockedSinceBreak, 0);
        lastWalkX = lastWalkZ = Double.NaN;
        haveLastLook = false;
    }

    public boolean enabled() {
        return cfg.diagnostics.get();
    }

    public void logConfig() {
        String line = String.format(
            "[" + cfg.profile.diagTag + " cfg] mode %s | area %s | range %.1f near %.1f | "
                + "maxDepth %d | rotate %s pitch %.0f..%.0f | "
                + "path %s autoWalk %s jump %s sprint %s | pauseWhileMoving %s creep %s sneak %s | "
                + "list %s (wl %d bl %d) | autoTool %s onlyPickaxe %s | returnToArea %s "
                + "| pattern %s correction %s | sweepSpd %.0f maxTurn %.0f packetBreak %s | gcd %.3f",
            cfg.mineMode.get(), cfg.useArea.get(), cfg.range.get(), cfg.nearMassGate(),
            cfg.maxDescentDepth.get(),
            cfg.rotate.get(), cfg.minPitch.get(), cfg.maxPitch.get(),
            cfg.usePathfinder.get(), cfg.autoWalk.get(), cfg.allowJump.get(), cfg.allowSprint.get(),
            cfg.pauseMiningWhileMoving.get(), cfg.creepIntoWall.get(), cfg.useSneak.get(),
            cfg.listMode.get(), cfg.whitelist.get().size(), cfg.blacklist.get().size(),
            cfg.autoTool.get(), cfg.onlyPickaxe.get(), cfg.returnToArea.get(),
            cfg.sweepPattern.get(), cfg.sweepCorrection.get(),
            cfg.sweepSpeed.get(), cfg.maxTurnSpeed.get(), cfg.packetBreak.get(),
            mouseQuantum());
        SmoleAddon.LOG.info(line);

    }

    /**
     * Fewest ticks this tick's aim could have cost — break time, stand-off and head speed.
     *
     * @param toolTicks what the TOOL claimed, before {@link BreakGrantWatch} weighed it
     *                  against the breaks. The two diverging is the whole reason the cap
     *                  used to read 1254%: on a mine that takes the block off the start
     *                  packet the tool's figure describes nothing that happens.
     */
    public void recordAimFloor(double ticksPerBlock, int toolTicks) {
        if (!(ticksPerBlock > 0)) return;
        aimFloorSum += ticksPerBlock;
        aimFloorN++;
        if (ticksPerBlock < aimFloorMin) aimFloorMin = ticksPerBlock;
        if (toolTicks > 0) {
            aimToolSum += toolTicks;
            aimToolN++;
        }
    }

    /** Best BPS the blocks aimed at this window allow, or 0 when nothing was aimed. */
    private double ceilingBps() {
        if (aimFloorN == 0) return 0.0;
        return 20.0 * aimFloorN / aimFloorSum;
    }

    public void onBlockBroke(int dx, int dy, int dz) {
        Arrays.fill(blockedSinceBreak, 0);
        if (!enabled()) return;
        if (dy < 0) brokeDown++; else brokeFlat++;

        breakDistSum += Math.sqrt((double) dx * dx + (double) dy * dy + (double) dz * dz);
        breakDistN++;

        shapeColumns.add((((long) dx) << 32) ^ (dz & 0xffffffffL));
        shapeDy[dy < 0 ? 0 : dy >= 2 ? 3 : dy + 1]++;
        if (dy >= 2 && Math.abs(dx) <= 1 && Math.abs(dz) <= 1) ceilingBreaks++;
    }

    private static String fastBreakTag() {
        FastBreakWatch fb = DigPacketFilter.fastBreak();
        return String.format(" fb d%.0f b%.0f %d/%d w%.0f",
            fb.delayBalanceMs(), fb.breakBalanceMs(),
            fb.delayFlags(), fb.breakFlags(), fb.worstDiffMs());
    }

    public void onDoorBroke(String blockId, int dx, int dy, int dz) {
        if (!enabled()) return;
        doorsBroke++;
        doorBlockId = blockId;
        doorDx = dx;
        doorDy = dy;
        doorDz = dz;
    }

    public void hopTaken() {
        if (!enabled()) return;
        hopsTaken++;
    }

    public void hopRefused(BlockPos face) {
        if (!enabled()) return;
        hopsRefused++;
        if (face == null || mc.level == null || mc.player == null) return;
        BlockPos feet = mc.player.blockPosition();
        hopBlockId = BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(face).getBlock()).toString();
        hopDx = face.getX() - feet.getX();
        hopDy = face.getY() - feet.getY();
        hopDz = face.getZ() - feet.getZ();
    }

    public void walkBranch(WalkBranch branch) {
        if (!enabled() || walkBranchTaken) return;
        walkBranchTaken = true;
        walkBranch[branch.ordinal()]++;
    }

    public void mineGate(MineGate gate, BlockPos offender, String veto) {
        if (!enabled() || mineGateTaken) return;
        mineGateTaken = true;
        mineGate[gate.ordinal()]++;
        if (gate != MineGate.NO_CANDIDATE || offender == null
                || mc.level == null || mc.player == null) {
            return;
        }
        BlockPos feet = mc.player.blockPosition();
        gateBlockId = BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(offender).getBlock())
            + " " + veto;
        gateDx = offender.getX() - feet.getX();
        gateDy = offender.getY() - feet.getY();
        gateDz = offender.getZ() - feet.getZ();
    }

    public String reachVetoTally = null;

    public void reachVetoes(String tally) {
        if (enabled()) reachVetoTally = tally;
    }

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
                    if (dx * dx + dz * dz < WALK_FROZEN_EPS_SQ) walkFrozenTicks++;
                }
            }
            case IDLE -> idleTicks++;
        }
        if (mc.player != null) {
            if (!Double.isNaN(lastWalkX)) {
                travelled += Math.hypot(mc.player.getX() - lastWalkX, mc.player.getZ() - lastWalkZ);
            }
            lastWalkX = mc.player.getX();
            lastWalkZ = mc.player.getZ();
            double py = mc.player.getY();
            if (Double.isNaN(windowStartY)) {
                windowStartY = py;
                yMin = yMax = py;
            } else {
                yMin = Math.min(yMin, py);
                yMax = Math.max(yMax, py);
            }
            windowEndY = py;
            if (mc.options != null && mc.options.keyJump.isDown()) jumpTicks++;
            boolean onGround = mc.player.onGround();
            if (!onGround) airTicks++;
            if (wasOnGround && !onGround) takeoffs++;
            wasOnGround = onGround;
            float y = ServerAim.yaw(mc.player.getYRot()), p = ServerAim.pitch(mc.player.getXRot());
            if (!havePitchRange) {
                pitchMin = pitchMax = p;
                havePitchRange = true;
            } else {
                pitchMin = Math.min(pitchMin, p);
                pitchMax = Math.max(pitchMax, p);
            }
            if (haveLastLook) {
                float dYaw = Mth.wrapDegrees(y - lastYaw);
                double step = Math.hypot(dYaw, p - lastPitch);
                headTravelDeg += step;
                unwrappedYaw += dYaw;
                yawMin = Math.min(yawMin, unwrappedYaw);
                yawMax = Math.max(yawMax, unwrappedYaw);
                if (step < HEAD_STILL_DEG) headStillTicks++;
                else if (step > HEAD_SNAP_DEG) headSnapTicks++;
                else headGlideTicks++;
            }
            lastYaw = y;
            lastPitch = p;
            haveLastLook = true;
        }
        if (lastState != null && lastState != state.get()) stateFlips++;
        lastState = state.get();
        if (descent.capped()) cappedTicks++;
        if (descent.dwelling()) dwellTicks++;
        if (descent.walkHeld()) walkHoldTicks++;
        if (descent.stepDwelling()) stepHoldTicks++;

        long elapsed = now - winStartMs;
        if (elapsed < 1000) return;

        int broke = brokeDown + brokeFlat;
        double bps = broke * 1000.0 / elapsed;
        double easesPerBlock = broke > 0 ? (double) transitions / broke : 0.0;
        double avgCand = miningTicks > 0 ? (double) candSum / miningTicks : 0.0;
        int fwdPct = miningTicks > 0 ? fwdTicks * 100 / miningTicks : 0;
        int closePct = miningTicks > 0 ? closeInTicks * 100 / miningTicks : 0;
        int roofPct = miningTicks > 0 ? roofTicks * 100 / miningTicks : 0;
        int frontPct = miningTicks > 0 ? frontDrillTicks * 100 / miningTicks : 0;
        boolean bandGoverns = cfg.feetBandGoverns();
        boolean capOn = bandGoverns && cfg.maxDescentDepth.get() > 0;
        int winTicks = miningTicks + walkingTicks + idleTicks;
        int capPct = winTicks > 0 ? cappedTicks * 100 / winTicks : 0;
        String depthStr = (capOn && descent.cycleTopY() != Integer.MIN_VALUE && mc.player != null)
            ? (descent.cycleTopY() - mc.player.blockPosition().getY()) + "/" + cfg.maxDescentDepth.get()
                + " c" + capPct + "%"
            : offReason(bandGoverns, cfg.maxDescentDepth.get());
        int dwellSet = DescentGovernor.LAYER_DWELL_TICKS;
        String dwellStr = (bandGoverns && dwellSet > 0)
            ? Math.min(descent.layerAgeTicks(), dwellSet) + "/" + dwellSet
                + " dw" + (winTicks > 0 ? dwellTicks * 100 / winTicks : 0) + "%"
            : offReason(bandGoverns, dwellSet);
        if (bandGoverns) {
            dwellStr += " wh" + (winTicks > 0 ? walkHoldTicks * 100 / winTicks : 0) + "%";
        }
        // The body's own pace, appended to the same token because it is the fourth brake on
        // the same floor and the only one that governs WALKING down rather than breaking
        // down. Suppressed with the knob so the line never carries a permanently-zero field.
        if (bandGoverns && dwellSet > 0) {
            dwellStr += " st" + (winTicks > 0 ? stepHoldTicks * 100 / winTicks : 0) + "%";
        }
        String blkStr = BreakGatePolicy.census(blocked)
            + BreakGatePolicy.typeTally(wlTypes)
            + BreakGatePolicy.offenderTag(wlBlockId, wlDx, wlDy, wlDz)
            + (cursorGrabs > 0 ? " grab " + cursorGrabs : "")
            + (progressAborts > 0
                ? String.format(" lost %d/%.1f", progressAborts, progressLostBlocks) : "")
            + (airborneBreakTicks > 0 ? " airbrk " + airborneBreakTicks : "");
        String aimStr = aimBlockId == null ? "-"
            : BreakGatePolicy.offenderTag(aimBlockId, aimDx, aimDy, aimDz).trim()
                + (aimOwnColumn ? " col" : "") + String.format(" off%.0f", aimOffDeg);
        String wlkStr = WalkBranch.census(walkBranch);
        String pinStr = pinFires + BreakGatePolicy.offenderTag(pinBlockId, pinDx, pinDy, pinDz);
        String gateStr = MineGate.census(mineGate)
            + (reachVetoTally == null ? "" : " nr[" + reachVetoTally + "]")
            + BreakGatePolicy.offenderTag(gateBlockId, gateDx, gateDy, gateDz);
        String hopStr = hopsTaken + "/" + hopsRefused
            + BreakGatePolicy.offenderTag(hopBlockId, hopDx, hopDy, hopDz);
        String ascStr = ascState
            + " m" + ascMassUp + "/" + ascMassHere + "/" + ascMassDown
            + " up" + ascClimbs + " x" + ascAbandons
            + (ascLadderTicks > 0 ? " lad" + ascLadderTicks : "")
            + (strandedEscapeTicks > 0 || crumbParkTicks > 0
                ? " strand" + strandedEscapeTicks + "/" + crumbParkTicks
                    + " [c" + strandClimbTicks + " w" + strandWalkTicks
                    + " d" + strandDigTicks + " s" + strandStuckTicks + "]"
                    + (strandFutileTicks > 0 ? " fut" + strandFutileTicks : "")
                    + (strandDestScan ? " dscan" : "")
                    + (strandAnchorDist >= 0
                        ? String.format(" a%.1f st%d", strandAnchorDist, strandStalled ? 1 : 0)
                        : "")
                : "")
            + (paceHoldTicks > 0 ? " pace" + paceHolds + "/" + paceHoldTicks : "")
            + (volProfile != null ? " " + volProfile : "")
            + (ladderArrestTicks > 0 ? " lad" + ladderArrestTicks : "")
            + (routeFires > 0
                ? String.format(" route%d/%.1f", routeFires, (double) routeLinks / routeFires)
                : "")
            + (descUpper >= 0
                ? String.format(" dsc u%d/%d now%d lvl%d",
                    descUpper, descLeftoverCap, descNowTicks, descLevel)
                : "")
            + (aimxTicks > 0
                ? " aimx" + aimxTicks + "/" + aimxSeen
                    + " st" + aimxStuck + " sta" + aimxStance + " sp" + aimxStep
                    + " r" + aimxRange + " g" + aimxGate + " air" + aimxAir
                    + " h" + aimxHard + " t" + aimxTool + " ac" + aimxAcc + " v" + aimxVis
                : "");
        String turnStr = turnRefusals + "/" + turnVetoRescued
            + (turnRefusals > 0
                ? String.format(" <h%.0f a%.0f>", turnRefusedHarvest, turnRefusedAngle)
                : "")
            + (turnVetoOffTicks > 0 ? " off" + turnVetoOffTicks : "")
            + (turnParkTicks > 0 ? " park" + turnParkTicks : "");
        String shapeStr = shapeColumns.size() + "col dy " + shapeDy[0] + "/" + shapeDy[1]
            + "/" + shapeDy[2] + "/" + shapeDy[3] + " ceil " + ceilingBreaks;
        double headDegPerSec = headTravelDeg * 1000.0 / elapsed;
        String deadStr = deadAim == null ? "-"
            : deadAim.windowTicks() + "/" + deadAim.windowLongestRun()
                + (deadAim.windowStillTicks() > 0 ? " still" + deadAim.windowStillTicks() : "");
        String headShape = headStillTicks + "/" + headGlideTicks + "/" + headSnapTicks;
        String roofStr = shelfColumns == 0 ? roofState
            : String.format("%s [%dc own%d alt%s]", roofState, shelfColumns, shelfOwnBlocks,
                shelfAltDist < 0 ? "-" : String.format("%.1f", shelfAltDist));
        double meanDist = breakDistN > 0 ? breakDistSum / breakDistN : 0;
        double dY = (Double.isNaN(windowStartY) || Double.isNaN(windowEndY))
            ? 0 : windowEndY - windowStartY;
        double yRange = Double.isNaN(windowStartY) ? 0 : yMax - yMin;
        double speed = travelled * 1000.0 / elapsed;
        int airPct = winTicks > 0 ? airTicks * 100 / winTicks : 0;
        String scanStr = scanSizeMax == 0 && scanSizeMin == Integer.MAX_VALUE ? "-"
            : scanSizeMin == scanSizeMax ? String.valueOf(scanSizeMax)
                : scanSizeMin + ".." + scanSizeMax;
        String idleStr = idleTicks == 0 ? ""
            : String.format(" idle r%d w%d g%d", idleNoReach, idleNoWalk, idleGated);
        String wtStr = (idleTicks == 0 || wtScanned < 0) ? ""
            : String.format(" wtgt %d bur%d wx%d sx%d via%d",
                wtScanned, wtBuried, wtWalkExcluded, wtStuckExcluded, wtViable)
                + (wtReachProbed > 0 ? String.format(" rch%d/%d", wtReachFailed, wtReachProbed) : "")
                + (wtHoley > 0 ? String.format(" hol%d", wtHoley) : "");
        String chainStr = (chainFires == 0 && chainPassFallback == 0 && faceDrifts == 0
                && chainCalls == 0) ? ""
            : String.format(" | chain %d/%d len%.1f pass%d no p%d r%d s%d g%d drift%d/%.0f",
                chainFires, chainCalls,
                chainFires > 0 ? (double) chainLinks / chainFires : 0.0,
                chainPassFallback, chainNoPool, chainNoRun, chainNoStroke, chainNoShot,
                faceDrifts, faceDriftDeg);
        String toolStr = !cfg.autoTool.get() ? ""
            : String.format(" | tool %d held%d", toolSwaps, toolHeld);
        int brokeAll = brokeDown + brokeFlat;
        String glideStr = glideBudgetDeg <= 0 ? ""
            : String.format(" | glide duty %.0f%% deg/blk %.1f link %.1f dry %d path %.1f n%d",
                100.0 * glideSpentDeg / glideBudgetDeg,
                brokeAll > 0 ? headTravelDeg / brokeAll : 0.0,
                glidePathN > 0 ? (double) glideLinks / glidePathN : 0.0,
                glideDry,
                glidePathN > 0 ? (double) glidePathSum / glidePathN : 0.0,
                glidePathN)
                + String.format(" retgt %d %.0fdeg %.0fms frm%d", retargets,
                    retargets > 0 ? retargetDeg / retargets : 0.0,
                    retargets > 0 ? retargetMs / retargets : 0.0,
                    retargetTicks);
        String pbStr = !cfg.packetBreak.get() ? ""
            : String.format(" | pb %d/%d/%d vsd%d skip w%d r%d gb%d gf%d cd%d rt%d none%d mis%d key%d cone%d[%d/%d/%d/%d] set%d agr%d",
                pbQueued, pbFired, pbLanded, vanillaStoodDown,
                pbSkipWanted, pbSkipReach, pbSkipGrindBlock,
                pbSkipGrindInFlight, pbSkipCooling, pbSkipRate,
                pbNoTarget, pbMisjudged, rateHeldTicks, pbSkipCone,
                coneBuckets[0], coneBuckets[1], coneBuckets[2], coneBuckets[3],
                pbSkipSettle, airGrindHeldTicks)
                + BreakGatePolicy.typeTally(gbTypes)
                + fastBreakTag();
        int brokeAimN = brokeAim[0] + brokeAim[1] + brokeAim[2] + brokeAim[3];
        String brkStr = brokeAimN == 0 ? ""
            : String.format(" | brk %d off[<10:%d <25:%d <45:%d 45+:%d] look%.0f%% "
                    + "| named %d off[<10:%d <25:%d <45:%d 45+:%d] look%.0f%%",
                brokeAimN, brokeAim[0], brokeAim[1], brokeAim[2], brokeAim[3],
                100.0 * brokeAim[0] / brokeAimN,
                brokeNamed, brokeAimNamed[0], brokeAimNamed[1], brokeAimNamed[2],
                brokeAimNamed[3], brokeNamed == 0 ? 0.0 : 100.0 * brokeAimNamed[0] / brokeNamed);
        String steepStr = steepestAimSrc == null ? ""
            : String.format(" <%s %.0f>", steepestAimSrc, steepestAimPitch);
        String doorStr = doorsBroke + "/" + BreakthroughPolicy.DOOR_BUDGET
            + " miss " + doorMissTicks
            + BreakGatePolicy.offenderTag(doorBlockId, doorDx, doorDy, doorDz);
        // BPS alone cannot say whether the module or the ground truth is the limit. The cap
        // is what the blocks aimed at this window allow at all; the percentage is how much of
        // it was taken. 100% of a cap of 5 is not a module problem — it is a tool that grinds
        // or a face worked too close to swing the head across. 50% of a cap of 20 is.
        double cap = ceilingBps();
        String capStr = cap <= 0 ? ""
            : String.format(" of %.1f cap (%.0f%%, best %.2f ticks/blk, tool %.0f)",
                cap, 100.0 * bps / cap, aimFloorMin,
                aimToolN == 0 ? 0.0 : aimToolSum / aimToolN);
        SmoleAddon.LOG.info(String.format("[" + cfg.profile.diagTag + " diag %.1fs] %.1f BPS%s (down %d / flat %d) | eases/blk %.1f snap %d/%d | "
                + "head %.0f deg/s | "
                + "stall %d | state M%d W%d I%d flips %d | shape %s | fwd %d%% close %d%% ledge %d hole %d roof %d%% %s front %d%% cmt %d reseed %d turn %s depth %s "
                + "| dwell %s | scan %s cand~%.1f | stuck %d/%d%s | latch %d xtgt %d "
                + "| dead %s | hd %s | yaw %.0f pitch %.0f..%.0f%s | spd %.1f b/s | dist %.1f "
                + "| air %d%% jmp %d takeoff %d dis%d dY %+.1f Yrng %.1f "
                + "%s| blk %s | aim %s | wpr %d appr %d door %s | wlk %s | froze %d | why %s | pin %s | hop %s | asc %s%s%s%s%s | fs %s",
            elapsed / 1000.0, bps, capStr, brokeDown, brokeFlat, easesPerBlock,
            snaps, transitions, headDegPerSec,
            stallTicks, miningTicks, walkingTicks, idleTicks,
            stateFlips, shapeStr + idleStr + wtStr, fwdPct, closePct, ledgeHolds, deepDropHolds,
            roofPct, roofStr,
            frontPct, commitTicks, reseeds, turnStr,
            depthStr, dwellStr, scanStr,
            avgCand, stuckExcluded, exclusions.stuckSize(),
            aimStallExcluded > 0 ? " aim" + aimStallExcluded : "", latchTicks,
            noBlockTargetTicks, deadStr, headShape, yawMax - yawMin, pitchMin, pitchMax, steepStr,
            speed, meanDist, airPct, jumpTicks, takeoffs, dismountTicks, dY, yRange, brkStr, blkStr, aimStr,
            walkPastReachable, approachHolds, doorStr, wlkStr,
            walkFrozenTicks, gateStr, pinStr, hopStr, ascStr, chainStr, toolStr, glideStr, pbStr, failsafeToken));

        winStartMs = now;
        clearWindow();
    }

    private float mouseQuantum() {
        return mc.options == null || mc.options.smoothCamera ? 0f
            : GcdQuantizer.quantum(mc.options.sensitivity().get());
    }

    public void sampleScan(int size) {
        if (size < scanSizeMin) scanSizeMin = size;
        if (size > scanSizeMax) scanSizeMax = size;
    }

    public void recordAimSource(String src, float pitch) {
        if (src != null && pitch > steepestAimPitch) {
            steepestAimPitch = pitch;
            steepestAimSrc = src;
        }
    }

    private String offReason(boolean bandGoverns, int setting) {
        if (!bandGoverns) return "off:mode";
        return setting <= 0 ? "off:cfg" : "off";
    }

    private void clearWindow() {
        brokeDown = brokeFlat = 0;
        aimFloorSum = 0;
        aimFloorN = 0;
        aimFloorMin = Double.MAX_VALUE;
        aimToolSum = 0;
        aimToolN = 0;
        shapeColumns.clear();
        Arrays.fill(shapeDy, 0);
        ceilingBreaks = 0;
        miningTicks = walkingTicks = idleTicks = 0;
        stateFlips = stallTicks = transitions = snaps = 0;
        candSum = walkPastReachable = approachHolds = fwdTicks = ledgeHolds = roofTicks = 0;
        closeInTicks = 0;
        deepDropHolds = 0;
        scanSizeMin = Integer.MAX_VALUE;
        scanSizeMax = 0;
        idleNoReach = idleNoWalk = idleGated = 0;
        wtScanned = -1;
        wtBuried = wtWalkExcluded = wtStuckExcluded = wtViable = 0;
        wtReachProbed = wtReachFailed = wtHoley = 0;
        chainFires = chainLinks = chainPassFallback = faceDrifts = 0;
        chainCalls = chainNoPool = chainNoRun = chainNoStroke = chainNoShot = 0;
        faceDriftDeg = 0f;
        toolSwaps = toolHeld = 0;
        glideBudgetDeg = glideSpentDeg = 0;
        glideLinks = glideDry = glidePathSum = glidePathN = 0;
        retargets = retargetTicks = 0;
        retargetDeg = retargetMs = 0;
        pbQueued = pbFired = pbLanded = pbMisjudged = 0;
        vanillaStoodDown = 0;
        rateHeldTicks = 0;
        airGrindHeldTicks = 0;
        pbSkipCone = 0;
        pbSkipSettle = 0;
        java.util.Arrays.fill(brokeAim, 0);
        java.util.Arrays.fill(brokeAimNamed, 0);
        brokeNamed = 0;
        ascLadderTicks = 0;
        java.util.Arrays.fill(coneBuckets, 0);
        dismountTicks = 0;
        pbSkipWanted = pbSkipReach = pbSkipGrindBlock = 0;
        pbSkipGrindInFlight = pbSkipCooling = pbSkipRate = 0;
        pbNoTarget = 0;
        steepestAimSrc = null;
        steepestAimPitch = -999f;
        doorsBroke = doorMissTicks = 0;
        doorBlockId = null;
        cursorGrabs = 0;
        headStillTicks = headGlideTicks = headSnapTicks = 0;
        breakDistSum = 0;
        breakDistN = 0;
        jumpTicks = airTicks = takeoffs = 0;
        windowStartY = windowEndY = Double.NaN;
        yMin = yMax = 0;
        travelled = 0;
        unwrappedYaw = yawMin = yawMax = 0;
        havePitchRange = false;
        if (deadAim != null) deadAim.clearWindow();
        stuckExcluded = aimStallExcluded = frontDrillTicks = commitTicks = reseeds = turnRefusals = turnVetoRescued = 0;
        turnRefusedHarvest = turnRefusedAngle = 0f;
        turnVetoOffTicks = turnParkTicks = 0;
        strandedEscapeTicks = crumbParkTicks = 0;
        strandClimbTicks = strandWalkTicks = strandDigTicks = strandStuckTicks = 0;
        strandFutileTicks = 0;
        strandDestScan = false;
        paceHolds = paceHoldTicks = 0;
        strandAnchorDist = -1;
        descUpper = -1;
        descLeftoverCap = 0;
        descLevel = 0;
        descNowTicks = 0;
        strandStalled = false;
        aimxTicks = 0;
        ladderArrestTicks = 0;
        routeFires = routeLinks = 0;
        headTravelDeg = 0;
        latchTicks = noBlockTargetTicks = cappedTicks = 0;
        dwellTicks = walkHoldTicks = stepHoldTicks = pinFires = 0;
        walkFrozenTicks = 0;
        hopsTaken = hopsRefused = 0;
        ascClimbs = ascAbandons = 0;
        progressAborts = 0;
        progressLostBlocks = 0f;
        airborneBreakTicks = 0;
        wlBlockId = null;
        aimBlockId = null;
        aimOffDeg = 0f;
        aimOwnColumn = false;
        wlTypes.clear();
        gbTypes.clear();
        pinBlockId = null;
        gateBlockId = null;
        reachVetoTally = null;
        hopBlockId = null;
        Arrays.fill(blocked, 0);
        Arrays.fill(walkBranch, 0);
        Arrays.fill(mineGate, 0);
    }
}
