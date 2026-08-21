package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import ru.smole.addon.feature.superminer.*;

import java.util.ArrayList;
import java.util.List;

/**
 * What to mine, and where to walk when there is nothing in reach.
 *
 * <p>Three questions, each with its own history of getting the answer wrong:
 *
 * <ul>
 *   <li><b>Which block now?</b> {@link #collectAimCandidates} for the sweep,
 *       {@link #findBestReachableBlock} for the rest. At-or-above-feet blocks
 *       outrank the floor regardless of distance — the block underfoot is always
 *       the nearest one, and picking it first is what dug the player into pits
 *       below the remaining mass.
 *   <li><b>Where to walk?</b> {@link #findWalkTarget} picks the <em>nearest</em>
 *       mass dense enough to be worth approaching — not the densest one anywhere
 *       (which sent the miner trekking past nearer blocks) and not a lone
 *       straggler (which produces the half-block-shuffle-and-nibble pattern).
 *   <li><b>Mine here or walk there?</b> {@link #mineBeatsWalk}, applied
 *       identically at the IDLE and WALKING decision points so the two cannot
 *       disagree and flap the state.
 * </ul>
 *
 * <p>Every pass reads block facts through {@link BlockScanner}'s memos, so the
 * four selectors that ask about the same block in the same tick cost one raycast
 * between them rather than four.
 */
public final class TargetSelector {

    /** Reachable at-or-above blocks that justify sweeping in place. */
    public static final int LOCAL_MASS_MIN = 4;
    // Sweep "only crumbs -> stop" guard: stop mining entirely only when FEWER than
    // this many mineable blocks remain within range*1.5 (direction-agnostic,
    // ignoring exclusions). Above it there is still a real mass to work — a floor
    // to dig straight down into, or an occluded/excluded pocket — so stopping
    // would strand legitimate descent.
    private static final int CRUMB_STOP_MIN = 8;
    /** How many occluded wanted blocks are probed for a door on a dead-end tick.
     *  {@code scanner.blocks} is nearest-first, and each probe is a raycast no memo can
     *  serve, so the search stops after the nearest few rather than casting across the
     *  whole {@code search-range} scan sphere. A door further out than this is a door the body should
     *  walk to, not punch from here. */
    private static final int DOOR_PROBE_LIMIT = 12;
    private static final int WALK_TARGET_CACHE_TICKS = 40; // 2s: cluster scoring is O(n * 125)
    /** ...and the cached winner is also dropped after this much travel, squared. The score
     *  is distance-weighted off the live eye, so two blocks of walking can already have
     *  reordered it. */
    private static final double WALK_TARGET_RESCAN_DISTSQ = 4.0;
    // MightyMiner-style selection-cost weights (non-angular part; the sweep adds
    // the angular term with coefficient 1). priority == 1 (no per-block priority).
    private static final float MINING_COEF = 3.0f;
    private static final float DISTANCE_COEF = 0.3f;

    private final Minecraft mc = Minecraft.getInstance();
    private final MinerSettings cfg;
    private final BlockScanner scanner;
    private final DescentGovernor descent;
    private final AscentGovernor ascent;
    private final MinerExclusions exclusions;
    private final HeadDriver head;
    private final MinerDiagnostics diag;

    // Per-tick memo of the walk target: it is queried 2-3x per tick, so compute it
    // once and advance its staleness age once per tick.
    private BlockPos walkTargetTick = null;
    private boolean walkTargetTickValid = false;

    // Per-tick memo of the last-resort "grind the stuck block anyway" valve. True
    // only when every in-range breakable block is stuck-excluded, so a lone
    // stubborn block gets ground instead of idling.
    private boolean stuckOverrideTick = false;
    private boolean stuckOverrideValid = false;

    // Per-tick memo of the breakthrough door: read by the candidate passes, the break
    // gate and the break watch, and they MUST see the same block or the gate opens on
    // something no selector nominated.
    private BlockPos doorTick = null;
    private boolean doorTickValid = false;
    /** Doors broken since the last genuine break. @see BreakthroughPolicy */
    private int doorsOpened = 0;

    private BlockPos walkTargetCached = null;
    private int walkTargetCacheAge = 0;
    /** Where the player stood when the cached walk target was scored. */
    private double walkTargetCachedAtX = Double.MAX_VALUE;
    private double walkTargetCachedAtZ = Double.MAX_VALUE;
    /** Whether the current walk target is a genuine dense mass (cluster >= MIN_VIABLE)
     *  rather than a lone-straggler fallback. Gates Sweep's speed-first straggler
     *  abandonment: only skip leftovers when there is a REAL mass to go to, else the
     *  bot would wander between distant stragglers mining nothing. */
    private boolean walkTargetViable = false;
    private boolean walkTargetCachedViable = false;

    public TargetSelector(MinerSettings cfg, BlockScanner scanner, DescentGovernor descent,
                          MinerExclusions exclusions, HeadDriver head, MinerDiagnostics diag,
                          AscentGovernor ascent) {
        this.cfg = cfg;
        this.scanner = scanner;
        this.descent = descent;
        this.exclusions = exclusions;
        this.head = head;
        this.diag = diag;
        this.ascent = ascent;
    }

    public void reset() {
        walkTargetTick = null;
        walkTargetTickValid = false;
        stuckOverrideValid = false;
        // Refills the door budget. reset() is called on module activation and on
        // relocation, and both mean "this is a different mine now" — see
        // BreakthroughPolicy for why nothing else refills it.
        doorTick = null;
        doorTickValid = false;
        doorsOpened = 0;
        walkTargetCached = null;
        walkTargetCacheAge = 0;
        walkTargetCachedAtX = Double.MAX_VALUE;
        walkTargetCachedAtZ = Double.MAX_VALUE;
        walkTargetViable = false;
        walkTargetCachedViable = false;
    }

    /**
     * Drop ONLY the cached walk-target winner, leaving the per-tick memo, the
     * viability flag and the cache age alone. This is what the layer-progression
     * paths do when the band changes: the old winner is in a band that is no
     * longer being worked, but nothing else about this tick's decisions is stale.
     */
    public void clearWalkTargetCache() {
        walkTargetCached = null;
    }

    /** Drop the per-tick memos. Must run once per tick before any decision. */
    public void startTick() {
        walkTargetTickValid = false;
        stuckOverrideValid = false;
        doorTickValid = false;
    }

    /** Whether the last {@link #findWalkTarget()} found a genuine dense mass
     *  rather than falling back on a lone straggler. */
    public boolean walkTargetViable() {
        return walkTargetViable;
    }

    /**
     * Whether a mass worth walking to is holding the floor shut this tick — the
     * {@code walk-before-descend} veto, bound into {@code DescentGovernor#walkHeld}.
     *
     * <p>Lives here because the walk target and its viability do. {@link #findWalkTarget()}
     * is memoized per tick and also refreshes {@code walkTargetViable}, so this is a couple
     * of comparisons however many times the governor asks.
     *
     * @see DigDownPolicy#walkMassHolds for why a self-clearing input is what keeps this
     *      from becoming the 2026-07-09 descend-nearby-radius lock
     */
    public boolean walkMassHoldsFloor() {
        if (mc.player == null) return false;
        double hold = cfg.walkBeforeDescend.get();
        if (hold <= 0) return false;              // early-out: skip the walk-target scan entirely
        BlockPos target = findWalkTarget();
        double distSq = target == null ? 0.0
            : reachDistSq(mc.player.getEyePosition(), target);
        return DigDownPolicy.walkMassHolds(
            target != null, walkTargetViable,
            mc.player.blockPosition().getY(), target == null ? 0 : target.getY(),
            distSq, hold * hold);
    }

    private boolean isNearMass(BlockPos target) {
        if (mc.player == null) return true;
        double gate = cfg.nearMassGate();
        return reachDistSq(mc.player.getEyePosition(), target) <= gate * gate;
    }
    /**
     * Enough reachable blocks in reach that sweeping right here beats walking
     * somewhere denser. While a NEAR at-or-above walk target remains, floor
     * blocks don't count toward the mass — digging below the feet is a
     * one-way trip and must not hold the player back from stepping onto the
     * adjacent upper mass. But when the remaining walkable work is itself
     * below the feet (standing on top of a flat mass, layer descent) or the
     * denser mass is too far to be stranded from, the row underfoot IS the
     * local mass: dig down where you stand instead of trekking to a distant
     * exposed edge. See {@link DigDownPolicy}.
     */
    private boolean hasLocalMass(BlockPos walkTarget) {
        if (mc.player == null || mc.level == null) return false;

        Vec3 eyePos = mc.player.getEyePosition();
        BlockPos playerPos = mc.player.blockPosition();
        // Count only blocks within the snug gate, not the full mining range: a
        // mass clipping the far edge of reach while walking forward must not
        // trip MINING. Doing so mined the leading crescent, walked a hair, and
        // mined the next crescent — the nibbling that wastes an approach. When
        // this fires the player is genuinely on/against the mass, so the
        // full-range sweep that follows clears a big chunk in one pass.
        double gate = cfg.nearMassGate();
        double gateSq = gate * gate;
        // One layer down always counts now, permission or not: FloorScopePolicy keeps the
        // feet-1 ring workable even while the brakes hold the sinking column, so a body
        // standing on mass it may legitimately mine must still read as "there is work here".
        // Gating this on the permission is what made a braked miner walk off a face it was
        // about to eat. See FloorScopePolicy.
        int minCountedY = playerPos.getY() - 1;

        // Collected rather than counted, because a COUNT is what was wrong here: eight blocks
        // scattered all round the body passed the same threshold as eight in one face, and the
        // two are not the same work. Measured 2026-08-20 at 17:08 — cand~8.3 held the module in
        // place while deg/blk ran 265, and 580 viable walk targets sat unused in the same
        // window. See LocalMassPolicy.
        FloatList yaws = new FloatList(), pitches = new FloatList();
        for (BlockPos pos : scanner.blocks) {
            if (pos.getY() < minCountedY) continue;
            Vec3 blockCenter = Vec3.atCenterOf(pos);
            if (eyePos.distanceToSqr(blockCenter) > gateSq) continue;

            BlockEval e = scanner.evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0) continue;
            if (!e.accessible) continue;
            if (!scanner.reachableFromEye(pos)) continue;

            double dx = blockCenter.x - eyePos.x, dy = blockCenter.y - eyePos.y,
                dz = blockCenter.z - eyePos.z;
            double horiz = Math.sqrt(dx * dx + dz * dz);
            yaws.add((float) (Math.toDegrees(Math.atan2(-dx, dz))));
            pitches.add((float) (-Math.toDegrees(Math.atan2(dy, horiz))));
        }
        return LocalMassPolicy.densestCluster(yaws.toArray(), pitches.toArray(),
            cfg.localMassCone.get()) >= LOCAL_MASS_MIN;
    }

    /** A growable float array — the pool is a few dozen entries and boxing it would be worse. */
    private static final class FloatList {
        private float[] a = new float[32];
        private int n = 0;

        void add(float v) {
            if (n == a.length) a = java.util.Arrays.copyOf(a, n * 2);
            a[n++] = v;
        }

        float[] toArray() {
            return java.util.Arrays.copyOf(a, n);
        }
    }
    /**
     * Whether a stuck-excluded block should be skipped by the selectors. Normally
     * yes — but the last-resort valve overrides it: if EVERY in-range breakable
     * block is stuck-excluded there is nothing else to do, so we grind the stubborn
     * one rather than idling at 0 BPS (the user's "hopeless situation" clause).
     */
    private boolean isStuckSkipped(BlockPos pos) {
        return !stuckOverride() && exclusions.stuckExcluded(pos.asLong());
    }
    /** Per-tick memo: are ALL in-range breakable candidates stuck-excluded? */
    private boolean stuckOverride() {
        if (stuckOverrideValid) return stuckOverrideTick;
        stuckOverrideTick = computeStuckOverride();
        stuckOverrideValid = true;
        return stuckOverrideTick;
    }
    private boolean computeStuckOverride() {
        if (mc.player == null || mc.level == null || exclusions.stuckSize() == 0) return false;
        Vec3 eyePos = mc.player.getEyePosition();
        BlockPos playerPos = mc.player.blockPosition();
        double rangeSq = cfg.range.get() * cfg.range.get();
        boolean sawExcluded = false;
        for (BlockPos pos : scanner.blocks) {
            if (reachDistSq(eyePos, pos) > rangeSq) continue;
            BlockEval e = scanner.evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0 || e.breakDelta <= 0f || !e.accessible) continue;
            if (scanner.visibleAimPoint(pos) == null) continue;
            if (exclusions.stuckExcluded(pos.asLong())) { sawExcluded = true; continue; }
            return false; // a real, breakable, non-excluded candidate exists → no override
        }
        return sawExcluded; // only stuck-excluded candidates remain → grind one anyway
    }
    /**
     * Whether to MINE the reachable block now instead of WALKING to the denser
     * walk-target mass. Applied identically at the IDLE and WALKING decision
     * points. Nearest-first: an at-or-above reachable block always mines here.
     * See {@link MineVsWalkPolicy}.
     */
    public boolean mineBeatsWalk(BlockPos reachable, BlockPos walkTarget) {
        if (reachable == null || mc.player == null) return false;
        if (walkTarget == null) return true;

        boolean upper = reachable.getY() >= mc.player.blockPosition().getY();
        if (upper) {
            // Non-Sweep: strict nearest-first — any at/above block is mined before
            // trekking (skip the pricey mass passes). Sweep is speed-first: a thin
            // scatter of leftovers is NOT worth grinding when a genuine denser mass
            // is worth walking to (sweeping a solid face is ~20 BPS, picking off
            // scattered blocks is far slower). So for Sweep, only mine an upper
            // block in place when the local mass is dense (near/local) OR there is
            // no real mass elsewhere to prefer (!walkTargetViable). This same
            // decision, applied at the WALKING re-entry gate, is what stops the
            // abandoned stragglers from snapping the state straight back to MINING.
            if (cfg.mineMode.get() != MineMode.Sweep) return true;
            boolean near = isNearMass(walkTarget);
            boolean local = !near && hasLocalMass(walkTarget);
            if (near || local || !walkTargetViable) return true;
            // ...and the mass over there has to be a genuinely DENSER face, not
            // merely "viable". walkTargetViable is WalkTargetPolicy's straggler
            // floor (cluster >= 3 in 125 cells) — a threshold for picking BETWEEN
            // walk targets, which as an abandonment test reads true for nearly
            // every leftover in a partly-mined mine. Gating on it alone is what
            // produced the reported "very long time looking for blocks": whole
            // seconds of WALKING at 0 BPS with wpr == the walking tick count,
            // trekking to a three-block "mass" (cand~2.4 on arrival), mining two,
            // and trekking again. See SweepAbandonPolicy.
            // Hoisted: clusterAround is a 125-cell probe and both counts are now read
            // twice — once by the abandonment, once by the approach commitment.
            int hereCluster = clusterAround(reachable);
            int thereCluster = clusterAround(walkTarget);
            if (SweepAbandonPolicy.abandon(hereCluster, thereCluster)) {
                if (cfg.diagnostics.get()) diag.walkPastReachable++;
                return false;
            }
            // ...and the abandonment cannot answer the case where "here" and "there"
            // are the SAME face: the counts tie, the ratio is ~1, and the approach
            // would terminate on the crescent the arm just reaches. Keep closing
            // until the working gate, where hasLocalMass takes over on its own.
            // See ApproachCommitPolicy.
            double reachDist = Math.sqrt(reachDistSq(mc.player.getEyePosition(), reachable));
            if (ApproachCommitPolicy.keepClosing(thereCluster, reachDist, cfg.nearMassGate())) {
                if (cfg.diagnostics.get()) diag.approachHolds++;
                return false;
            }
            return true;
        }
        // Floor-only: defer to the near/local mass (dig-down) decision so a lone
        // floor block does not bore a shaft straight down.
        boolean near = isNearMass(walkTarget);
        boolean local = !near && hasLocalMass(walkTarget); // hasLocalMass is the pricey pass
        boolean mine = MineVsWalkPolicy.mineInPlace(true, false, true, near, local);
        // Diag: a reachable (floor-only) block was present but we chose to WALK to
        // the denser mass instead of mining it — the "goes to farther blocks" case.
        if (cfg.diagnostics.get() && !mine) diag.walkPastReachable++;
        return mine;
    }
    /**
     * Sweep speed-first stop condition: true when no viable dense mass exists
     * anywhere in scan range — only scattered crumbs are left. {@code walkTargetViable}
     * (set in {@link #scanWalkTarget}: a cluster &gt;= MIN_VIABLE was found) is
     * refreshed by the {@link #findWalkTarget()} call. When a real mass IS present
     * the bot walks to it instead of stopping, so this only reports "nothing worth
     * mining" — the cue to stand down rather than grind/spin the leftovers.
     */
    public boolean sweepOnlyCrumbsLeft() {
        findWalkTarget();                 // refresh walkTargetViable for this tick
        if (walkTargetViable) return false;   // a real distant mass to WALK to
        // No viable distant mass — but only STOP if there is also barely anything
        // mineable nearby. A floor to dig straight down into, or an occluded /
        // stall-excluded pocket, is NOT a viable WALK target yet still real work:
        // stopping there was stranding layer descent ("mined 3 layers then stuck").
        return nearbyMineableCount() < CRUMB_STOP_MIN;
    }
    /** Count of still-mineable blocks within range*1.5 of the eye, direction- and
     *  exclusion-agnostic, capped at {@link #CRUMB_STOP_MIN} (early-out). Tells
     *  "a few scattered crumbs" (stop) from "a real mass, incl. a floor below or a
     *  pocket we can't currently walk-target" (keep working). */
    private int nearbyMineableCount() {
        if (mc.player == null) return 0;
        Vec3 eye = mc.player.getEyePosition();
        double r = cfg.range.get() * 1.5;
        double rSq = r * r;
        int n = 0;
        for (BlockPos pos : scanner.blocks) {
            if (reachDistSq(eye, pos) <= rSq && ++n >= CRUMB_STOP_MIN) {
                return n;
            }
        }
        return n;
    }
    /**
     * The below-feet vertical brakes, in one place.
     *
     * <p>{@link #collectAimCandidates}, {@link #hasMineableCandidate} and the
     * breakthrough door search must refuse the same block, or the miner does through
     * one what it was forbidden through another — which is exactly how the depth cap
     * came to read {@code c100%} while the player sank a layer a second. The two hot
     * loops carried this rule twice already, with a comment on the second copy saying
     * so; a third copy was not survivable.
     *
     * <p>At or above the feet this is always true: these are descent brakes and
     * nothing else.
     */
    private boolean stanceAllows(BlockPos pos, BlockPos playerPos,
                                 boolean digDownAllowed, boolean dwelling) {
        if (pos.getY() >= playerPos.getY()) return true;
        // Both halves — the scoped descent permission and the spared footing — asked
        // through the one definition the break gate asks as well. See BelowFeetPolicy
        // for what asking only the first half cost.
        return BelowFeetPolicy.mineable(digDownAllowed,
            pos.getX() == playerPos.getX() && pos.getZ() == playerPos.getZ(),
            playerPos.getY() - pos.getY(),
            inWalkPath(pos, playerPos),
            dwelling);
    }

    /**
     * The same question, resolved against the live world for a caller that has no candidate
     * pass to hang it on — the break gate.
     *
     * <p>The gate needs it because the sweep does not break what it aims at: it breaks what
     * the crosshair crosses with the attack key held down, so a block this method refuses is
     * one graze away from breaking anyway. It costs the two governor reads a candidate pass
     * would have hoisted, once per tick. @see BelowFeetPolicy
     */
    public boolean stanceAllows(BlockPos pos) {
        if (pos == null || mc.player == null) return true;
        BlockPos playerPos = mc.player.blockPosition();
        if (pos.getY() >= playerPos.getY()) return true;
        return stanceAllows(pos, playerPos, descent.floorAllowed(findWalkTarget()), descent.dwelling());
    }

    /**
     * The step a committed carve is sparing — refused here for exactly the reason
     * {@code MinerStateMachine#stepRefuses} refuses it at the break gate.
     *
     * <p><b>The bug this closes.</b> {@link BreakBlocker#STEP}'s javadoc says "nothing aims
     * at it — the carve targets the three cells around it", and that was true of the CARVE
     * branch of the aim chain and of nothing else. The step is a wanted block like any other
     * (in the reported mine, a {@code tnt}), and it is by construction the nearest block
     * dead ahead at feet level — which is the top pick for {@code FrontDrillPolicy} and, with
     * a turn cost of ~0, the highest-value pass {@link SweepPassPolicy#pick} can score. So
     * the sweep committed to it, the gate refused it, and the attack key stayed up for the
     * whole carve-and-hop episode.
     *
     * <p>Measured 2026-08-07: 24 windows carried a {@code step} gate tick and averaged
     * 10.0 BPS against the session's 14.0; the session's only two 0.0 BPS seconds were both
     * {@code asc hop} with {@code step 20/20} — every mining tick of the second refused —
     * one of them with 31 candidates in reach. That is the reported «смотрит наверх,
     * вскапывает блоки и думает 1-2 секунды»: the carve cells sit at {@code feet+2}, so
     * clearing them IS looking up, and the dead second is what follows.
     *
     * <p>Deliberately asked of {@link AscentGovernor} rather than re-derived, and applied
     * through this one method rather than at each loop: the aim pool, the MINING gate and
     * the breakthrough door must refuse the same block, or the miner does through one what
     * it was forbidden through another — the same sentence {@link #stanceAllows} carries,
     * and the same failure.
     *
     * <p>Bounded by the carve's own deadline, so a step can never be barred for longer than
     * the commitment that is sparing it.
     */
    private boolean sparedStep(BlockPos pos) {
        AscentGovernor.Carve carve = ascent.carve();
        return carve != null && pos.equals(carve.step());
    }

    public List<SweepAimController.Candidate> collectAimCandidates() {
        List<SweepAimController.Candidate> candidates = new ArrayList<>();
        if (mc.player == null || mc.level == null) return candidates;

        Vec3 eyePos = mc.player.getEyePosition();
        BlockPos playerPos = mc.player.blockPosition();
        double rangeSq = cfg.range.get() * cfg.range.get();

        // Top-down: blocks below the feet are the floor the player stands
        // on. Mining them while a NEAR at-or-above mass is still walkable digs
        // a pit the player cannot climb out of, stranding the upper blocks
        // unmined — the floor unlocks when the remaining walkable work is
        // itself below (layer descent, cleanup) or the upper mass is too far
        // to be stranded from (flat field: dig down where you stand).
        BlockPos walkTarget = findWalkTarget();
        // Layer done → descend: the floor unlocks and the far upper crumbs of the
        // spent layer are dropped so the sweep commits to digging straight down
        // instead of trekking across the layer to a lone leftover.
        boolean descend = descent.descendNow();
        boolean digDownAllowed = descent.floorAllowed(walkTarget); // folds in `descend` and the depth cap
        boolean dwelling = descent.dwelling();
        double nearGateSq = cfg.nearMassGate() * cfg.nearMassGate();

        // Census of the ten ways a block drops out, published only when the pool comes back
        // EMPTY — which is the only case anyone needs it for, and keeps it off every other
        // tick. tickMining returns on an empty pool BEFORE the blk/why censuses run, so a
        // dead MINING tick used to print `blk - why -` and name nothing: on 2026-08-19 the
        // DIG exit ran 370 ticks over a scan set of 2 and broke nothing, and there was no way
        // to tell "genuinely nothing there" from "a filter is rejecting it".
        int cxStuck=0, cxStance=0, cxStep=0, cxRange=0, cxGate=0,
            cxAir=0, cxHard=0, cxTool=0, cxAcc=0, cxVis=0;

        for (BlockPos pos : scanner.blocks) {
            if (isStuckSkipped(pos)) { cxStuck++; continue; } // won't break (unless all that's left)
            boolean below = pos.getY() < playerPos.getY();
            if (!stanceAllows(pos, playerPos, digDownAllowed, dwelling)) { cxStance++; continue; }
            if (sparedStep(pos)) { cxStep++; continue; }

            Vec3 blockCenter = Vec3.atCenterOf(pos);
            double distSq = reachDistSq(eyePos, pos);
            if (distSq > rangeSq) { cxRange++; continue; }
            // Descending: abandon the scattered upper crumbs beyond arm's reach
            // (the allowed <20% remnant). A crumb still snug at the feet is mined
            // in passing, but nothing far enough to require a trek.
            if (descend && !below && distSq > nearGateSq) { cxGate++; continue; }

            BlockEval e = scanner.evalAt(playerPos, pos);
            if (e.state.isAir()) { cxAir++; continue; }
            if (e.hardness < 0) { cxHard++; continue; }

            if (e.breakDelta <= 0f) { cxTool++; continue; } // current tool cannot make progress

            if (!e.accessible) { cxAcc++; continue; }
            // The sweep aims at the exact point the visibility raycast passed,
            // so the crosshair is guaranteed to land on this block and not on
            // whatever is in front of it.
            Vec3 aimPoint = scanner.visibleAimPoint(pos);
            if (aimPoint == null) { cxVis++; continue; }

            int breakTicks = e.breakTicks;
            // MightyMiner-style selection cost (non-angular part; the sweep adds
            // the angular term with coefficient 1, and priority == 1). breakTicks
            // stands in for hardness/miningSpeed, and floor blocks are penalised so
            // they go last — mine everything at eye level first, then take the ground
            // out from under yourself (our dig-down safety, absent from MightyMiner).
            //
            // NOT read in Sweep mode. costBias reaches the selector only through
            // SweepAimController.selectTarget; the sweep endpoint comes from
            // SweepPassPolicy.pick, which scores harvest-per-degree. Its floor-last
            // rule is SweepPassPolicy.FLOOR_WEIGHT, applied by tickSweepMining — keep
            // the two in step, and do not "fix" a dig-down ordering bug here without
            // checking which mode is actually running.
            float costBias = breakTicks * MINING_COEF + (float) distSq * DISTANCE_COEF;
            if (pos.getY() < playerPos.getY()) {
                costBias += (playerPos.getY() - pos.getY()) * 10f;
            }
            // yawTo is given the BLOCK, not just the point: the bearing may only be
            // discarded for the player's own column, and an aim point on the near face
            // of a wall the body is pressed against sits ~0.35 blocks out. Judging that
            // point on its own distance is what froze the yaw and left the head staring
            // at the floor at 0 BPS. See AimConditioningPolicy#degenerate.
            candidates.add(new SweepAimController.Candidate(
                pos.asLong(), head.yawTo(aimPoint, pos), head.pitchTo(aimPoint), costBias, breakTicks));
        }
        // Nothing aimable, but something wanted is sitting behind something else: offer
        // the door as the single candidate. One candidate is all the sweep needs — it
        // flies the head there, the creep pushes the body in, and the break gate
        // recognises the same memoized block. See BreakthroughPolicy.
        if (candidates.isEmpty()) {
            BlockPos door = breakthroughDoor();
            if (door != null) {
                Vec3 doorAim = scanner.visibleAimPoint(door);
                if (doorAim != null) {
                    candidates.add(new SweepAimController.Candidate(
                        door.asLong(), head.yawTo(doorAim, door), head.pitchTo(doorAim),
                        0f, scanner.evalAt(mc.player.blockPosition(), door).breakTicks));
                }
            }
        }
        // Only on an empty pool: see the census declaration above for why. Published as a
        // snapshot rather than accumulated, because the question it answers is "what refused
        // everything on THIS dead tick", and a sum over a window would blur two causes into one.
        if (candidates.isEmpty() && cfg.diagnostics.get()) {
            diag.aimxSeen = scanner.blocks.size();
            diag.aimxStuck = cxStuck;   diag.aimxStance = cxStance; diag.aimxStep = cxStep;
            diag.aimxRange = cxRange;   diag.aimxGate = cxGate;     diag.aimxAir = cxAir;
            diag.aimxHard = cxHard;     diag.aimxTool = cxTool;     diag.aimxAcc = cxAcc;
            diag.aimxVis = cxVis;       diag.aimxTicks++;
        }
        return candidates;
    }
    /**
     * Whether collectAimCandidates would yield at least one block right now —
     * the same filters (range, hardness, tool progress, floor dig-down veto,
     * accessibility, visible aim point), early-outing on the first hit. Every
     * MINING entry is gated on this rather than on findBestReachableBlock() !=
     * null: findBestReachableBlock ignores the dig-down veto, so a floor block
     * it reports as "reachable" can be filtered out of the actual sweep, leaving
     * MINING with nothing to do. Gating here guarantees an unworkable walk
     * target instead falls through to the walk/exclusion path (forward progress)
     * rather than flapping MINING<->WALKING while mining nothing.
     *
     * <p>"Ordinary" because the breakthrough door is deliberately NOT counted here:
     * {@link #computeBreakthroughDoor} asks this method what a dead end is, so folding
     * the door in would make the two mutually recursive. The public gate that does
     * count it is {@link #hasMineableCandidate}.
     */
    public boolean hasOrdinaryCandidate() {
        if (mc.player == null || mc.level == null) return false;

        Vec3 eyePos = mc.player.getEyePosition();
        BlockPos playerPos = mc.player.blockPosition();
        double rangeSq = cfg.range.get() * cfg.range.get();
        // Mirror collectAimCandidates' descend gating so MINING is only entered
        // on a block the sweep will actually keep (else it flaps MINING<->WALKING
        // on a far crumb collectAimCandidates drops).
        boolean descend = descent.descendNow();
        boolean digDownAllowed = descent.floorAllowed(findWalkTarget()); // folds in `descend` and the depth cap
        boolean dwelling = descent.dwelling();
        double nearGateSq = cfg.nearMassGate() * cfg.nearMassGate();

        for (BlockPos pos : scanner.blocks) {
            if (isStuckSkipped(pos)) continue;
            boolean below = pos.getY() < playerPos.getY();
            // Same scoping as collectAimCandidates — see stanceAllows. These two filters
            // must agree block for block or MINING is entered on candidates the sweep
            // then drops, which is the MINING<->WALKING flap this method prevents.
            if (!stanceAllows(pos, playerPos, digDownAllowed, dwelling)) continue;
            if (sparedStep(pos)) continue;
            double distSq = reachDistSq(eyePos, pos);
            if (distSq > rangeSq) continue;
            if (descend && !below && distSq > nearGateSq) continue;

            BlockState blockState = mc.level.getBlockState(pos);
            if (blockState.isAir() || blockState.getDestroySpeed(mc.level, pos) < 0) continue;
            if (blockState.getDestroyProgress(mc.player, mc.level, pos) <= 0f) continue;
            if (!BlockScanner.isBlockAccessible(playerPos, pos)) continue;
            if (scanner.visibleAimPoint(pos) == null) continue;

            return true;
        }
        return false;
    }

    /**
     * Whether MINING has anything to do — an ordinary candidate, or a door to open.
     *
     * <p>The door has to be counted here as well as in {@link #collectAimCandidates},
     * or the two disagree and the machine flaps MINING&lt;-&gt;WALKING while breaking
     * nothing, which is the documented reason this gate exists at all.
     */
    public boolean hasMineableCandidate() {
        return hasOrdinaryCandidate() || breakthroughDoor() != null;
    }

    /**
     * The block to break in order to get at wanted mass that nothing can aim at.
     *
     * <p>Resolved at most once per tick and memoized, because three consumers read it
     * — both candidate passes and the break gate — and a gate opening on a block the
     * selectors did not nominate is a key held on something nobody decided to break.
     *
     * <p>Computes only on a dead-end tick and only while the budget lasts, so on an
     * ordinary mining tick this costs one integer comparison. See
     * {@link BreakthroughPolicy}.
     */
    public BlockPos breakthroughDoor() {
        if (doorTickValid) return doorTick;
        doorTickValid = true;
        doorTick = computeBreakthroughDoor();
        return doorTick;
    }

    /**
     * The door already resolved this tick, without resolving one. The break gate and
     * the break watch read this: they run on every tick, including the great majority
     * that are not dead ends, and must not pay for a scan to be told "no door".
     */
    public BlockPos committedDoor() {
        return doorTickValid ? doorTick : null;
    }

    /** Doors broken since the last genuine break — the diagnostics token. */
    public int doorsOpened() {
        return doorsOpened;
    }

    /** A door came down: spend one unit of budget. */
    public void onDoorBroke() {
        doorsOpened = BreakthroughPolicy.afterDoorBroke(doorsOpened);
    }

    /** A block the list wants came down: the episode paid off, refill. */
    public void onGenuineBreak() {
        doorsOpened = BreakthroughPolicy.afterGenuineBreak();
    }

    private BlockPos computeBreakthroughDoor() {
        if (mc.player == null || mc.level == null) return null;
        // Budget first: on a spent episode this is the whole cost of the feature.
        if (!BreakthroughPolicy.mayOpen(true, doorsOpened)) return null;
        // ...then the dead end. hasOrdinaryCandidate, NOT hasMineableCandidate — the
        // latter calls back into this method. Both callers reach here only after their
        // own pass came out empty, so this second scan runs on dead-end ticks and
        // nowhere else, and its raycasts are served by the aim-point memo the first
        // pass just filled.
        if (hasOrdinaryCandidate()) return null;

        Vec3 eyePos = mc.player.getEyePosition();
        BlockPos playerPos = mc.player.blockPosition();
        double rangeSq = cfg.range.get() * cfg.range.get();
        boolean descend = descent.descendNow();
        boolean digDownAllowed = descent.floorAllowed(findWalkTarget());
        boolean dwelling = descent.dwelling();
        double nearGateSq = cfg.nearMassGate() * cfg.nearMassGate();
        int probed = 0;

        for (BlockPos pos : scanner.blocks) {
            if (probed >= DOOR_PROBE_LIMIT) break;
            // Every filter hasOrdinaryCandidate applies, in its order — a door onto a
            // block the sweep would drop anyway buys nothing and spends budget.
            if (isStuckSkipped(pos)) continue;
            if (!stanceAllows(pos, playerPos, digDownAllowed, dwelling)) continue;
            double distSq = reachDistSq(eyePos, pos);
            if (distSq > rangeSq) continue;
            if (descend && pos.getY() >= playerPos.getY() && distSq > nearGateSq) continue;
            BlockEval e = scanner.evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0 || e.breakDelta <= 0f || !e.accessible) continue;
            // ...except the last one, inverted. Only blocks refused for OCCLUSION have a
            // door; anything the filters above dropped was dropped for a reason no
            // amount of breaking can fix.
            if (scanner.visibleAimPoint(pos) != null) continue;

            probed++;
            BlockPos door = scanner.findOccluder(eyePos, pos);
            if (door != null && doorWorkable(door, playerPos, eyePos, rangeSq,
                                             digDownAllowed, dwelling)) {
                return door;
            }
        }
        return null;
    }

    /**
     * Whether this door may be broken. The list filter and the scan band are the only
     * two gates a door is exempt from — everything below is either physics or a
     * protection the user asked for, and overriding any of it would be doing through
     * the breakthrough what the miner is forbidden through the sweep.
     */
    private boolean doorWorkable(BlockPos door, BlockPos playerPos, Vec3 eyePos,
                                 double rangeSq, boolean digDownAllowed, boolean dwelling) {
        // Held the crosshair on it and it did not break: server-protected, and it will
        // not break this time either.
        if (exclusions.stuckExcluded(door.asLong())) return false;
        // The user drew a box. A door outside it is someone else's block.
        if (!scanner.insideArea(door)) return false;
        if (reachDistSq(eyePos, door) > rangeSq) return false;
        BlockEval e = scanner.evalAt(playerPos, door);
        if (e.state.isAir() || e.hardness < 0 || e.breakDelta <= 0f || !e.accessible) return false;
        // Descent brakes: a door under the feet is still the ground under the feet.
        if (!stanceAllows(door, playerPos, digDownAllowed, dwelling)) return false;
        // The step a committed carve is sparing. Taking it out drops the landing and the
        // body falls back exactly where it started. See AscentGovernor.
        if (sparedStep(door)) return false;
        // And it has to be aimable itself, or this trades one unreachable block for
        // another. A second layer of wall is opened by the NEXT dead-end tick, on the
        // next unit of budget — never by recursing here.
        return scanner.visibleAimPoint(door) != null;
    }
    /**
     * Diagnostics only: which {@link #hasMineableCandidate()} filter refuses
     * {@code pos}, in that method's own evaluation order, or {@code "-"} when it
     * would be accepted.
     *
     * <p>Exists because {@link MineGate#NO_CANDIDATE} names the disagreement but
     * not its cause, and the two selectors disagree for five structurally
     * different reasons that want five different fixes: a block out of mining
     * range means the body never arrived, a floor veto means the dig-down
     * permission is shut, a zero break-delta means the held tool cannot touch the
     * mass at all, and so on. Naming it costs one string per second on the tick
     * the gate actually fires, and turns the next session's log into the answer
     * instead of the next round of guessing.
     *
     * <p>Deliberately re-derives everything from the world rather than sharing a
     * code path with {@link #hasMineableCandidate()}: that method early-outs on
     * the first accepted block, so it has no per-block verdict to hand back, and
     * threading one through it would put a diagnostics branch inside the hot
     * scan every tick.
     */
    public String candidateVeto(BlockPos pos) {
        if (pos == null) return "nopos";
        if (mc.player == null || mc.level == null) return "noworld";

        BlockPos playerPos = mc.player.blockPosition();
        if (isStuckSkipped(pos)) return "stuck";
        // hasOrdinaryCandidate refuses the spared step right after the stance; without it
        // this mirror answers "-" for the one block a committed carve depends on surviving.
        if (sparedStep(pos)) return "step";

        boolean below = pos.getY() < playerPos.getY();
        // Mirrors the real filter, scoping included — a diagnostic that reports "floor" for
        // a ring block the sweep actually keeps sends the next session hunting a veto that
        // never fired. See FloorScopePolicy.
        if (below && !FloorScopePolicy.mineable(descent.floorAllowed(findWalkTarget()),
                pos.getX() == playerPos.getX() && pos.getZ() == playerPos.getZ(),
                playerPos.getY() - pos.getY())) return "floor";
        if (below && !StepDownPolicy.mayMineFooting(inWalkPath(pos, playerPos), descent.dwelling()))
            return "path";

        double distSq = reachDistSq(mc.player.getEyePosition(), pos);
        if (distSq > cfg.range.get() * cfg.range.get()) return "range";

        double nearGateSq = cfg.nearMassGate() * cfg.nearMassGate();
        if (descent.descendNow() && !below && distSq > nearGateSq) return "descend";

        BlockState state = mc.level.getBlockState(pos);
        if (state.isAir()) return "air";
        if (state.getDestroySpeed(mc.level, pos) < 0) return "unbreakable";
        if (state.getDestroyProgress(mc.player, mc.level, pos) <= 0f) return "tool";
        if (!BlockScanner.isBlockAccessible(playerPos, pos)) return "access";
        if (scanner.visibleAimPoint(pos) == null) return "aim";
        return "-";
    }

    /**
     * Whether a below-feet block is the footing of a cell the body is walking toward.
     *
     * <p>Measured off the LIVE yaw, exactly like the creep's own probe: the creep pushes the
     * body along the live head, so that — not the frozen sweep face — is where the body is
     * going. Only the layer immediately under the feet can be stepped into, so nothing deeper
     * is this rule's business. @see StepDownPolicy#mayMineFooting
     */
    private boolean inWalkPath(BlockPos pos, BlockPos playerPos) {
        if (mc.player == null) return false;
        if (playerPos.getY() - pos.getY() != 1) return false;
        double dx = pos.getX() + 0.5 - mc.player.getX();
        double dz = pos.getZ() + 0.5 - mc.player.getZ();
        double yawRad = Math.toRadians(mc.player.getYRot());
        double forward = dx * -Math.sin(yawRad) + dz * Math.cos(yawRad);
        return StepDownPolicy.inPath(forward, Math.sqrt(dx * dx + dz * dz));
    }

    /**
     * Diagnostics only: which {@link #findBestReachableBlock} filter refuses {@code pos}, in
     * that method's own evaluation order, or {@code "-"} when it would be accepted.
     *
     * <p><b>Not {@link #candidateVeto}, and confusing the two cost a round.</b> That mirror
     * is of {@link #hasOrdinaryCandidate}, which carries the descent stance, the spared step
     * and a tool test this method does not — and lacks the airborne insta-break ban, which
     * this method does. Wiring it to {@code nr} therefore reported vetoes that never fired
     * and hid the one that did: 68 % of probes came back {@code "-"}. See
     * {@link ReachVetoPolicy} for the measurement.
     *
     * <p>The two {@code continue}s in the loop that are NOT filters — {@code bestIsUpper &&
     * !upper} and {@code distSq >= bestDistSq} — are ranking skips, and both require a block
     * to have been accepted already, so neither can contribute to a null. They are correctly
     * absent here.
     */
    public String reachableVeto(BlockPos pos) {
        if (pos == null) return "nopos";
        if (mc.player == null || mc.level == null) return "noworld";

        BlockPos playerPos = mc.player.blockPosition();
        double rangeSq = cfg.range.get() * cfg.range.get();
        double distSq = mc.player.getEyePosition().distanceToSqr(Vec3.atCenterOf(pos));
        boolean upper = pos.getY() >= playerPos.getY();
        boolean descend = descent.descendNow();
        double nearGateSq = cfg.nearMassGate() * cfg.nearMassGate();
        // Ground, and nothing else. Vanilla's last act in Player.getDestroySpeed is
        // `onGround() ? f : f / 5`, so a ladder that holds the body and water that floats it
        // both still mine at a fifth speed. This term used to exempt both, on the reasoning
        // that they "hold the player, who mines fine there" — the first half is true and the
        // second does not follow. See LadderSlidePolicy#minesAtFullSpeed for what it cost.
        boolean airborne = !LadderSlidePolicy.minesAtFullSpeed(mc.player.onClimbable(),
            mc.player.onGround(), mc.player.getDeltaMovement().y);

        BlockEval e = scanner.evalAt(playerPos, pos);
        return ReachVetoPolicy.veto(
            isStuckSkipped(pos),
            distSq > rangeSq,
            descend && upper && distSq > nearGateSq,
            e.state.isAir(),
            e.hardness < 0,
            airborne && e.breakDelta < 1.0F,
            !e.accessible,
            !scanner.reachableFromEye(pos));
    }

    public BlockPos findBestReachableBlock() {
        return findBestReachableBlock(true);
    }
    /**
     * @param gateAirborne when true, mid-air only insta-breakable blocks count
     *   as reachable (stops jump-and-swing loops on the MINING entry paths).
     *   shouldReturn passes false: an already-active MINING state must survive
     *   airborne blips, or every hop would release LMB and reset progress.
     */
    public BlockPos findBestReachableBlock(boolean gateAirborne) {
        if (mc.player == null || mc.level == null || scanner.blocks.isEmpty()) return null;

        Vec3 eyePos = mc.player.getEyePosition();
        BlockPos playerPos = mc.player.blockPosition();
        double rangeSq = cfg.range.get() * cfg.range.get();
        // Same single predicate as reachableVeto's, and for the same reason: only the ground
        // mines at full speed. The old comment here called the afloat penalty a false
        // positive — "would wrongly fail the insta check forever" — but a body that cannot
        // one-shot is exactly what this veto exists to refuse, so failing it is the veto
        // working. See LadderSlidePolicy#minesAtFullSpeed.
        boolean airborne = gateAirborne && !LadderSlidePolicy.minesAtFullSpeed(
            mc.player.onClimbable(), mc.player.onGround(), mc.player.getDeltaMovement().y);

        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        // At-or-above-feet blocks outrank the floor regardless of distance:
        // the block underfoot is always the nearest one, and picking it first
        // is what dug the player into pits below the remaining mass.
        boolean bestIsUpper = false;
        // Layer done → descend: the unconditional upper preference is exactly
        // what hides the floor while a far crumb lingers, so ignore far upper
        // crumbs here too. With them gone this returns the floor, and the
        // mine-vs-walk gate then digs down instead of trekking to a leftover.
        boolean descend = descent.descendNow();
        double nearGateSq = descend ? cfg.nearMassGate() * cfg.nearMassGate() : 0.0;

        for (BlockPos pos : scanner.blocks) {
            if (isStuckSkipped(pos)) continue;
            boolean upper = pos.getY() >= playerPos.getY();
            if (bestIsUpper && !upper) continue;

            Vec3 blockCenter = Vec3.atCenterOf(pos);
            double distSq = eyePos.distanceToSqr(blockCenter);
            if (distSq > rangeSq) continue;
            if (descend && upper && distSq > nearGateSq) continue;
            if (upper == bestIsUpper && distSq >= bestDistSq) continue;

            BlockEval e = scanner.evalAt(playerPos, pos);
            if (e.state.isAir()) continue;
            if (e.hardness < 0) continue;

            // Mid-air a block is only worth targeting when it insta-breaks:
            // slower tools cannot finish before landing, which caused an
            // endless jump-and-swing loop against blocks visible only at the
            // jump apex.
            if (airborne && e.breakDelta < 1.0F) continue;

            if (!e.accessible) continue;
            if (!scanner.reachableFromEye(pos)) continue;

            best = pos;
            bestDistSq = distSq;
            bestIsUpper = upper;
        }

        return best;
    }
    /**
     * Where to walk when nothing is reachable: the <em>nearest</em> mass dense
     * enough to be worth approaching, not the densest one anywhere (which sent
     * the miner trekking past nearer blocks) and not a lone straggler (which
     * produces the half-block-shuffle-and-nibble pattern). Score is capped
     * density minus a distance-dominant penalty; lone stragglers are a fallback
     * only when no real mass remains. See {@link WalkTargetPolicy}. The winner is
     * cached briefly — the scan is O(n * 125) — and recomputed when it breaks,
     * gets excluded or goes stale.
     */
    public BlockPos findWalkTarget() {
        if (walkTargetTickValid) return walkTargetTick;
        walkTargetTick = computeWalkTarget();
        walkTargetTickValid = true;
        return walkTargetTick;
    }
    private BlockPos computeWalkTarget() {
        if (mc.player == null || scanner.blocks.isEmpty()) return null;

        // The cached winner is only still the winner from roughly where it was picked.
        // The score is distance-weighted off the live eye (WalkTargetPolicy.DIST_WEIGHT),
        // so after a couple of blocks of travel the ranking it encodes is simply out of
        // date — and holding it for the full two seconds is part of "walks to the far one
        // when there are nearer blocks": the miner commits to a target chosen several
        // blocks ago and walks past mass that has since become much closer. Re-scan on a
        // real move; the tick cache and the age cap still keep the O(n*125) scan rare.
        boolean movedSinceCache = walkTargetCachedAtX != Double.MAX_VALUE
            && mc.player.distanceToSqr(walkTargetCachedAtX, mc.player.getY(), walkTargetCachedAtZ)
               > WALK_TARGET_RESCAN_DISTSQ;
        if (walkTargetCached != null
            && ++walkTargetCacheAge <= WALK_TARGET_CACHE_TICKS
            && !movedSinceCache
            && scanner.contains(walkTargetCached)
            && !exclusions.walkExcluded(walkTargetCached.asLong())) {
            walkTargetViable = walkTargetCachedViable; // keep viability in sync on a cache hit
            return walkTargetCached;
        }
        walkTargetCacheAge = 0;
        walkTargetCached = null;
        walkTargetCachedAtX = mc.player.getX();
        walkTargetCachedAtZ = mc.player.getZ();

        BlockPos best = scanWalkTarget();

        // Safety valve: a session-long build-up of walk-target exclusions can
        // bury every workable mass so the scan finds nothing and the miner idles
        // until 30s TTLs expire — the "toggle it off/on to reposition again" bug
        // in the default (non-layer) config, where nothing else clears the set.
        // When starved, wipe the exclusions once (rate-limited) and re-scan: the
        // automatic equivalent of a manual toggle.
        if (exclusions.tryStarvationClear(best == null)) {
            best = scanWalkTarget();
        }

        walkTargetCached = best;
        walkTargetCachedViable = walkTargetViable;
        return best;
    }
    /**
     * Score every non-excluded, surface-exposed block by cluster density (minus
     * distance and top-down penalties) and return the best walk target, or null
     * if none qualifies. Extracted from {@link #computeWalkTarget()} so the
     * exclusion safety valve can re-run it after a clear. Caller guarantees
     * {@code mc.player != null} and a non-empty {@code scanner.blocks}.
     */
    private BlockPos scanWalkTarget() {
        Vec3 eyePos = mc.player.getEyePosition();
        BlockPos playerPos = mc.player.blockPosition();
        // Best among viable masses (cluster >= MIN_VIABLE_CLUSTER) and its
        // no-jump variant; plus a fallback over ANY candidate so lone stragglers
        // are still eventually mined when no real mass remains. See WalkTargetPolicy.
        BlockPos best = null;
        double bestScore = -Double.MAX_VALUE;
        BlockPos bestNoJump = null;
        double bestNoJumpScore = -Double.MAX_VALUE;
        BlockPos fallback = null;
        double fallbackScore = -Double.MAX_VALUE;
        BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
        BlockPos[] topPos = new BlockPos[TOP_N];
        double[] topScore = new double[TOP_N];
        java.util.Arrays.fill(topScore, -Double.MAX_VALUE);

        // Census of the four ways a block drops out, published for the diagnostics line.
        // The fallback below accepts ANY non-excluded block with an air neighbour, so a
        // null result over a NON-EMPTY scan set means every block failed one of these —
        // and on 2026-08-19 there was no way to tell which, for twenty-four seconds. Free:
        // the loop already evaluates each predicate.
        int seen = 0, buried = 0, walkExcl = 0, stuckExcl = 0, viable = 0;

        for (BlockPos pos : scanner.blocks) {
            seen++;
            if (exclusions.walkExcluded(pos.asLong())) { walkExcl++; continue; }
            if (exclusions.stuckExcluded(pos.asLong())) { stuckExcl++; continue; } // won't break
            // Buried interior blocks score highest on cluster density but have
            // no exposed face to stand at or aim for: walking to them cycles
            // through no-stand-spot exclusions. Approach the mass by its
            // surface — the face of a thick wall scores nearly as high.
            if (!hasAirNeighbor(pos)) { buried++; continue; }

            int cluster = 0;
            for (int dx = -2; dx <= 2; dx++) {
                for (int dy = -2; dy <= 2; dy++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        probe.set(pos.getX() + dx, pos.getY() + dy, pos.getZ() + dz);
                        if (scanner.contains(probe)) cluster++;
                    }
                }
            }
            double dist = Math.sqrt(eyePos.distanceToSqr(Vec3.atCenterOf(pos)));
            // Nearest-among-viable, capped-density scoring (was cluster - dist*0.5,
            // which let a far dense mass beat a near sparse one ~9-18x).
            double score = WalkTargetPolicy.score(cluster, dist);
            // Top-down: clusters below the feet are a one-way trip (the mass
            // left above may become unclimbable), so the floor is walked to
            // last. Clusters so high their base can't be worked from the
            // ground are docked too — straight-line walking can't scale them.
            if (pos.getY() < playerPos.getY()) {
                score -= (playerPos.getY() - pos.getY()) * 1.5;
            } else if (pos.getY() > playerPos.getY() + 2) {
                score -= (pos.getY() - playerPos.getY() - 2) * 2.0;
            }

            if (score > fallbackScore) {
                fallbackScore = score;
                fallback = pos;
            }
            if (WalkTargetPolicy.viable(cluster)) {
                viable++;
                // Keep the strongest few for the stand-spot probe below. The probe is world
                // access and the loop runs over the whole scan set (up to several thousand
                // blocks), so it is paid on a bounded shortlist instead of on everything.
                if (score > topScore[TOP_N - 1]) {
                    int at = TOP_N - 1;
                    while (at > 0 && score > topScore[at - 1]) {
                        topScore[at] = topScore[at - 1];
                        topPos[at] = topPos[at - 1];
                        at--;
                    }
                    topScore[at] = score;
                    topPos[at] = pos.immutable();
                }
                if (score > bestScore) {
                    bestScore = score;
                    best = pos;
                }
                if (pos.getY() <= playerPos.getY() && score > bestNoJumpScore) {
                    bestNoJumpScore = score;
                    bestNoJump = pos;
                }
            }
        }

        if (cfg.diagnostics.get()) {
            diag.wtScanned = seen;
            diag.wtBuried = buried;
            diag.wtWalkExcluded = walkExcl;
            diag.wtStuckExcluded = stuckExcl;
            diag.wtViable = viable;
        }

        // Re-rank the shortlist by whether the body would have anywhere to stand when it got
        // there. Learning that by walking is what produced the wandering: the target was
        // scored on density and distance alone, the arrival failed with `nr[range access]`,
        // the position went into the walk exclusions, and the exclusions expire. See
        // WalkReachPolicy -- the penalty is soft, so this re-orders and never refuses.
        int reachProbed = 0, reachFailed = 0;
        double bestAdjusted = -Double.MAX_VALUE;
        BlockPos bestByReach = null;
        for (int i = 0; i < TOP_N; i++) {
            if (topPos[i] == null) continue;
            reachProbed++;
            boolean stands = standSpotBeside(topPos[i]);
            if (!stands) reachFailed++;
            double adjusted = WalkReachPolicy.adjust(topScore[i], stands);
            if (adjusted > bestAdjusted) {
                bestAdjusted = adjusted;
                bestByReach = topPos[i];
            }
        }
        if (bestByReach != null) {
            best = bestByReach;
            bestScore = bestAdjusted;
        }
        if (cfg.diagnostics.get()) {
            diag.wtReachProbed = reachProbed;
            diag.wtReachFailed = reachFailed;
        }

        // No real mass anywhere — take the best straggler so it still gets mined
        // instead of idling. Otherwise prefer a real mass. `walkTargetViable`
        // records which case this is for the Sweep straggler-abandonment gate.
        walkTargetViable = best != null;
        if (best == null) return fallback;

        // Prefer no-jump clusters unless they are clearly worse
        if (!cfg.allowJump.get() && bestNoJump != null && bestNoJumpScore >= bestScore - 4.0) {
            best = bestNoJump;
        }
        return best;
    }
    /**
     * The 5x5x5 count of still-wanted blocks centred on {@code pos} — the same
     * density measure {@link #scanWalkTarget()} scores walk targets by, so a
     * "here" and a "there" reading are directly comparable. 125 set lookups, no
     * world access; see {@link SweepAbandonPolicy} for what reads it.
     */
    private int clusterAround(BlockPos pos) {
        if (pos == null) return 0;
        BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
        int n = 0;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    probe.set(pos.getX() + dx, pos.getY() + dy, pos.getZ() + dz);
                    if (scanner.contains(probe)) n++;
                }
            }
        }
        return n;
    }
    /**
     * How many of the strongest walk targets get a stand-spot probe.
     *
     * <p>Six. The probe is world access and {@link #scanWalkTarget()} runs over the entire scan
     * set, which reaches several thousand blocks once {@code search-range} and {@code
     * scan-height} are opened up; probing all of them would cost more than the walk it saves.
     * Six is enough that a shortlist of near-equal masses is decided on footing rather than on
     * a fraction of a block of distance.
     */
    private static final int TOP_N = 6;

    /**
     * Whether there is anywhere beside this block for the body to stand.
     *
     * <p>The four horizontal neighbours, at the block's own level and one above it — a face is
     * worked either from the floor beside it or from the top of the course below. Vanilla's
     * three conditions and nothing more ({@link WalkReachPolicy#standable}); this is not a path
     * test and is not meant to be, because it runs before the pathfinder is asked and only has
     * to tell a face with a floor in front of it from a wall with no approach.
     */
    private boolean standSpotBeside(BlockPos pos) {
        if (mc.level == null) return true;
        BlockPos.MutableBlockPos feet = new BlockPos.MutableBlockPos();
        for (Direction d : Direction.Plane.HORIZONTAL) {
            for (int dy = 0; dy <= 1; dy++) {
                feet.set(pos.getX() + d.getStepX(), pos.getY() + dy, pos.getZ() + d.getStepZ());
                boolean feetFree = mc.level.getBlockState(feet).isAir();
                boolean headFree = mc.level.getBlockState(feet.above()).isAir();
                boolean floor = !mc.level.getBlockState(feet.below()).isAir();
                if (WalkReachPolicy.standable(feetFree, headFree, floor)) return true;
            }
        }
        return false;
    }

    /**
     * Squared distance from the eye to the nearest AIM POINT on the block — the closest place
     * the crosshair can actually come to rest, which is what every gate in front of a break
     * has to ask.
     *
     * <p>Two corrections, in this order. These gates first used the block CENTRE, up to half a
     * block further straight on and 0.866 corner-on, so the module reached less than the same
     * player does by hand. They were then moved to the box's nearest point, which reaches
     * FURTHER than the crosshair can — the nearest point of a box is a corner and no aim point
     * is ever offered at a corner — and that opened a band where a block was targeted, held,
     * and could not be broken at all. See {@link BlockReachPolicy}, which keeps both measures
     * side by side so the two questions cannot be confused again.
     */
    private double reachDistSq(Vec3 eye, BlockPos pos) {
        return BlockReachPolicy.nearestDistSq(eye.x, eye.y, eye.z,
            pos.getX(), pos.getY(), pos.getZ());
    }

    private boolean hasAirNeighbor(BlockPos pos) {
        if (mc.level == null) return true;
        for (Direction d : Direction.values()) {
            if (mc.level.getBlockState(pos.relative(d)).isAir()) return true;
        }
        return false;
    }
    public BlockPos findNextTarget(BlockPos targetBlock) {
        BlockPos nextTarget = null;
        if (mc.player == null || mc.level == null || targetBlock == null) return null;

        Vec3 eyePos = mc.player.getEyePosition();
        BlockPos playerPos = mc.player.blockPosition();
        double rangeSq = cfg.range.get() * cfg.range.get();
        double bestDistSq = Double.MAX_VALUE;

        for (BlockPos pos : scanner.blocks) {
            if (pos.equals(targetBlock)) continue;

            Vec3 blockCenter = Vec3.atCenterOf(pos);
            double distSq = eyePos.distanceToSqr(blockCenter);
            if (distSq > rangeSq || distSq >= bestDistSq) continue;

            BlockEval e = scanner.evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0) continue;
            if (!e.accessible) continue;
            if (!scanner.reachableFromEye(pos)) continue;

            nextTarget = pos;
            bestDistSq = distSq;
        }
        return nextTarget;
    }
    /**
     * Write a block off as one the crosshair is making no progress on, so every
     * mining selector skips it for the stuck TTL.
     *
     * <p>Distinct from {@link #excludeWalkCluster} and that is the whole point: the
     * walk set is not consulted by {@code collectAimCandidates}, so excluding a
     * cluster as a walk DESTINATION leaves the sweep free to keep aiming at it. The
     * module's own stuck-watch normally fills this set, but it only ever fires on a
     * block the crosshair is resting on that the miner WANTS — and the 2026-08-04
     * freeze had the crosshair parked on un-whitelisted rim, so it never fired
     * ({@code stuck 0/0} in every window) while the sweep re-picked the same aim
     * twenty times a second.
     */
    public void excludeStuckAim(BlockPos pos) {
        exclusions.excludeStuck(pos.asLong());
    }

    /**
     * Exclude a failed walk target plus every listed block stacked above it:
     * if the base of a column cannot be worked, the blocks above it cannot be
     * either (a ceiling chimney is unworkable as a whole).
     */
    public void excludeWalkColumn(BlockPos target) {
        exclusions.excludeWalk(target.asLong());
        for (BlockPos pos : scanner.blocks) {
            if (pos.getX() == target.getX() && pos.getZ() == target.getZ() && pos.getY() > target.getY()) {
                exclusions.excludeWalk(pos.asLong());
            }
        }
        walkTargetTickValid = false;
    }
    /**
     * Exclude the whole scored cluster around a failed walk target — the same
     * 5x5x5 neighbourhood findWalkTarget scores on — not just the single block.
     * A single-block exclusion lets findWalkTarget immediately re-nominate an
     * adjacent block of the same cluster, so an unwalkable mass fixates the
     * miner; excluding the neighbourhood makes it actually move on.
     */
    public void excludeWalkCluster(BlockPos center) {
        exclusions.excludeWalk(center.asLong());
        BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    p.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    if (scanner.contains(p)) exclusions.excludeWalk(p.asLong());
                }
            }
        }
        walkTargetTickValid = false;
    }
}
