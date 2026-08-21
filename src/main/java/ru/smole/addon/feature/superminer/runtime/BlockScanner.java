package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.Item;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import ru.smole.addon.feature.superminer.ScanBandPolicy;
import ru.smole.addon.feature.superminer.*;

import java.util.*;

/**
 * What is out there and whether the crosshair can reach it.
 *
 * <p>Owns the scanned candidate set and the two cross-tick memos that keep the
 * selectors affordable. Every other collaborator reads the world's mineable
 * geometry through this class and nowhere else.
 *
 * <p><b>The memos are the performance story.</b> Four target-selection passes
 * ask the same questions about the same blocks every tick. Recomputing them cost
 * 2-4 duplicate raycasts per block per tick; here each block's eye-independent
 * facts ({@link #evalAt}) and its aim point ({@link #visibleAimPoint}) are
 * computed once. They persist ACROSS ticks and are invalidated selectively —
 * see {@link #invalidateStale} — so a stable mining sweep does near-zero
 * raycasts. Every trigger only ever DROPS entries, never serves stale data as
 * fresh, so a missed invalidation is at worst one selection tick stale and
 * self-corrects on the next trigger or the periodic rescan.
 */
public final class BlockScanner {

    private static final int SCAN_INTERVAL = 10;
    /** When the area is exhausted, rescan the search-range cube at most this often
     *  instead of every tick. */
    private static final int EMPTY_SCAN_INTERVAL = 5;
    /**
     * Rescan as soon as the body has moved this far (squared) from where the last
     * scan was taken, whatever the tick throttle says.
     *
     * <p>In free mode the scan set is a sphere centred on the player, so the ONLY
     * thing that makes it describe the world is the player still being where it was
     * taken from. The throttle never knew that: for up to {@link #SCAN_INTERVAL}
     * ticks after a fall, a long walk or a server teleport, every selector was
     * deciding from a set centred somewhere the body no longer is — and in the
     * teleport case that is half a second of candidate positions tens of blocks
     * away, which read as "nothing is reachable" and put the machine in IDLE.
     *
     * <p>1.5 blocks: about a third of mining reach, so the sphere is never
     * materially wrong, and far enough that ordinary creep-into-the-face mining
     * (which barely moves the body) keeps hitting the throttle instead. It costs at
     * most one extra scan per ~7 ticks of actual travel, and none at all while
     * standing and mining.
     */
    private static final double SCAN_MOVE_EPS_SQ = 2.25;
    private static final double EVAL_EYE_EPS = 0.25;
    /** Marks a block PROVEN unreachable, as distinct from absent == not yet computed. */
    private static final Vec3 AIM_MISS = new Vec3(Double.NaN, Double.NaN, Double.NaN);

    /**
     * Layers ABOVE the feet the free-Sweep band keeps.
     *
     * <p>The eye sits ~1.62 above the feet, so a block at {@code feet + 3} is about 1.4
     * above the eye and comfortably inside the 4.5 reach — it is the ceiling of a
     * two-high corridor plus one. Past that the mass is not this layer's work: it is what
     * the miner used to walk away to, and what stranded it below its own diggings.
     *
     * <p>Held in {@link CreepProbePolicy} rather than here because the forward creep has to
     * probe exactly this band — it may close on mass the sweep can aim at and no other — and
     * a band the two classes agreed on only by coincidence is a band that drifts. Which it
     * did: the creep probed the body's 1x2 slot alone and stopped firing altogether once the
     * work moved above it.
     */
    private static final int BAND_ABOVE_MIN = CreepProbePolicy.PROBE_ABOVE;

    /**
     * Layers BELOW the feet the free-Sweep band keeps.
     *
     * <p>Floored at {@link DescentGovernor#DESCEND_FLOOR_SOLID_MIN} and not chosen
     * independently: the descend trigger proves the column underfoot is safe by probing
     * {@code contains()} that many blocks down, so a shallower band would report an empty
     * column for solid ground and disable descent altogether — the band would quietly
     * become the very lock-up it is meant to avoid.
     */
    private static final int BAND_BELOW = DescentGovernor.DESCEND_FLOOR_SOLID_MIN;

    private final Minecraft mc = Minecraft.getInstance();
    private final MinerSettings cfg;
    private final MiningArea area;

    /** The scan set. Stable identity — cleared and refilled, never replaced. */
    public final List<BlockPos> blocks = new ArrayList<>();
    public final Set<BlockPos> blockSet = new HashSet<>();

    private int scanTicks = 0;

    private final Map<Long, Vec3> aimPointMemo = new HashMap<>();
    private final Map<Long, BlockEval> evalMemo = new HashMap<>();

    private Vec3 lastEvalEyePos;
    private Item lastHeldItem;

    /** Eye position the current scan set was collected from; see {@link #SCAN_MOVE_EPS_SQ}. */
    private Vec3 lastScanPos;

    /** The block currently being watched for a completed break. Written by the
     *  mining driver, consumed by {@link #invalidateStale}. */
    public BlockPos evalBreakWatch;

    public BlockScanner(MinerSettings cfg, MiningArea area) {
        this.cfg = cfg;
        this.area = area;
    }

    public void reset() {
        blocks.clear();
        blockSet.clear();
        scanTicks = SCAN_INTERVAL; // scan on the first tick, then throttle
        evalMemo.clear();
        aimPointMemo.clear();
        lastEvalEyePos = null;
        lastHeldItem = null;
        lastScanPos = null;
        evalBreakWatch = null;
    }

    public void clear() {
        blocks.clear();
        blockSet.clear();
    }

    public boolean isEmpty() {
        return blocks.isEmpty();
    }

    public boolean contains(BlockPos pos) {
        return blockSet.contains(pos);
    }

    /**
     * Whether the break gate may hold the attack key on this position.
     *
     * <p>Not {@link #contains}: that answers "did the last scan collect this", and
     * the scan is a throttled snapshot of a banded sphere, so it says no to plenty
     * of blocks the user plainly wants mined — see {@link WantedBlockPolicy}. The
     * set stays the fast path and everything else is re-asked live, which costs one
     * block-state lookup on the miss and nothing at all on the hit.
     */
    public boolean wantedAt(BlockPos pos) {
        if (blockSet.contains(pos)) return true;
        if (mc.level == null) return false;
        BlockState state = mc.level.getBlockState(pos);
        return WantedBlockPolicy.wanted(false,
            state.isAir(),
            state.getDestroySpeed(mc.level, pos) < 0,
            listAllows(state.getBlock()),
            area.contains(pos));   // true whenever area mode is off
    }

    /** Whether area mode is off, or this position is inside the box. The door search
     *  asks this directly because a door is by definition NOT in the scan set, and the
     *  scan is where every other consumer's area test already happened. */
    public boolean insideArea(BlockPos pos) {
        return area.contains(pos);
    }

    /**
     * Whether the user's list settings allow mining this block type. The scan
     * applies the same rule per cell with the settings hoisted out of its ~24k-cell
     * loop; this is the single-block form the break gate asks. Keep the two in step
     * — they are the same rule and a drift between them is a gate that refuses
     * blocks the scan collected, or the reverse.
     */
    private boolean listAllows(Block block) {
        return listAllows(cfg.listMode.get(), cfg.whitelist.get(), cfg.blacklist.get(), block);
    }

    private static boolean listAllows(ListMode mode, List<Block> wl, List<Block> bl, Block block) {
        if (mode == ListMode.Whitelist) return wl.contains(block);
        if (mode == ListMode.Blacklist) return !bl.contains(block);
        return true;
    }

    // ------------------------------------------------------------ invalidation

    /**
     * Drop whatever the world has invalidated since last tick.
     *
     * @return the block that just finished breaking, if one did — the caller may
     *         need to react to terrain opening up (a walk route can become stale
     *         when a wall next to it comes down). Null otherwise.
     */
    public BlockPos invalidateStale() {
        if (mc.player == null || mc.level == null) return null;

        // (a) player moved enough that reachability/aim points may have shifted
        Vec3 evalEye = mc.player.getEyePosition();
        if (EvalInvalidation.eyeMoved(lastEvalEyePos, evalEye, EVAL_EYE_EPS)) {
            evalMemo.clear();
            aimPointMemo.clear();
            lastEvalEyePos = evalEye;
        }
        // (b) held tool changed -> break progress per tool changed
        Item held = mc.player.getMainHandItem().getItem();
        if (held != lastHeldItem) { evalMemo.clear(); lastHeldItem = held; }
        // (c) the block we were breaking is now air -> its neighbourhood's occlusion/facts
        // changed. Only the AIM target, which in Sweep is a small minority of what actually
        // breaks; the rest is caught where it is read, by the live-state compare in
        // {@link #evalAt}. This stays because it also reports the break to the caller.
        if (evalBreakWatch != null && mc.level.getBlockState(evalBreakWatch).isAir()) {
            BlockPos broke = evalBreakWatch;
            invalidateAround(broke);
            evalBreakWatch = null;
            return broke;
        }
        return null;
    }

    /** Drops both cross-tick memos for every block in the (2r+1)^3 cube around p. */
    public void invalidateAround(BlockPos p) {
        for (long k : EvalInvalidation.neighborhoodKeys(p, 1)) {
            evalMemo.remove(k);
            aimPointMemo.remove(k);
        }
    }

    // ------------------------------------------------------------------- scan

    /** Periodic block scan, throttling the empty-area rescan off every-tick — and
     *  overriding the throttle entirely once the body has left the sphere the last
     *  scan was centred on (see {@link #SCAN_MOVE_EPS_SQ}). */
    public void tickScan() {
        scanTicks++;
        if (scanTicks >= SCAN_INTERVAL
                || (blocks.isEmpty() && scanTicks >= EMPTY_SCAN_INTERVAL)
                || movedSinceScan()) {
            rescan();
        }
    }

    /** Whether the body has moved far enough that the scan set no longer describes
     *  where it stands. Answers false before the first scan — {@code lastScanPos} is
     *  set by the scan itself, and the throttle already fires on the first tick. */
    private boolean movedSinceScan() {
        if (lastScanPos == null || mc.player == null) return false;
        return mc.player.getEyePosition().distanceToSqr(lastScanPos) > SCAN_MOVE_EPS_SQ;
    }

    /** Scan now and restart the throttle. */
    public void rescan() {
        scanBlocks();
        scanTicks = 0;
    }

    private void scanBlocks() {
        blocks.clear();
        blockSet.clear();
        if (mc.player == null || mc.level == null) return;

        Vec3 eyePos = mc.player.getEyePosition();
        BlockPos playerPos = mc.player.blockPosition();
        lastScanPos = eyePos;

        double extendedRange = cfg.searchRange.get();
        double extendedRangeSq = extendedRange * extendedRange;

        int minX, minY, minZ, maxX, maxY, maxZ;

        if (cfg.useArea.get()) {
            minX = area.minX(); minY = area.minY(); minZ = area.minZ();
            maxX = area.maxX(); maxY = area.maxY(); maxZ = area.maxZ();
        } else {
            int radius = (int) Math.ceil(extendedRange);
            minX = playerPos.getX() - radius;
            minY = playerPos.getY() - radius;
            minZ = playerPos.getZ() - radius;
            maxX = playerPos.getX() + radius;
            maxY = playerPos.getY() + radius;
            maxZ = playerPos.getZ() + radius;
        }

        // Vertical bounds. Without them Sweep scanned the whole search-range sphere, some 41
        // layers tall, so the selectors could nominate a walk target ten blocks overhead
        // and the permission gates had to argue it back down one brake at a time. The
        // band clamps the candidate set instead: mass far above or far below is not
        // merely deprioritised, it does not exist.
        //
        // Anchored on the feet, not on the box — layer mining banded the box itself and
        // was cut, so this is the only vertical discipline there is, in area mode and
        // free mining alike.
        int layerMinY = minY;
        int layerMaxY = maxY;
        boolean banded = false;
        if (freeBandGoverns()) {
            layerMinY = Math.max(minY, playerPos.getY() - BAND_BELOW);
            // Never below the creep's own probe. The two used to be one constant precisely so
            // they could not drift — the creep must be able to close on mass the sweep can aim
            // at — and the floor is what keeps that true now that the scan may reach higher.
            // Above the floor they are deliberately different questions: the creep probes what
            // the BODY can step into, the scan bounds what the module can SEE, and nothing the
            // sweep can actually mine sits outside `range` (4.5) whatever this is set to. What
            // the extra height buys is a walk target on a wall the body has to travel to.
            int bandAbove = ScanBandPolicy.above(
                cfg.scanHeight.get(), BAND_ABOVE_MIN, cfg.maxDescentDepth.get());
            layerMaxY = Math.min(maxY, playerPos.getY() + bandAbove);
            banded = true;
        }

        boolean areaMode = cfg.useArea.get();

        collect(minX, maxX, minZ, maxZ, layerMinY, layerMaxY, areaMode, extendedRangeSq, eyePos);

        // Anti-wedge escape, and the reason this band is safe where the 2026-07-09
        // descend-nearby experiment was not. A vertical clamp that can starve the miner
        // is a lock-up waiting to happen: with an empty candidate set the state machine
        // goes IDLE, and every previous attempt at vertical discipline died exactly
        // there. So the band is a PREFERENCE that degrades to the old behaviour the
        // instant it would cost the miner its work — one extra scan, only ever on a tick
        // that was about to find nothing at all.
        if (banded && blocks.isEmpty()) {
            collect(minX, maxX, minZ, maxZ, minY, maxY, areaMode, extendedRangeSq, eyePos);
        }

        // Sort by distance, penalize blocks above player when jump is disabled.
        // Key is computed inline (no Vec3.ofCenter allocation per comparison).
        final double eyeX = eyePos.x, eyeY = eyePos.y, eyeZ = eyePos.z;
        final boolean penalizeUp = !cfg.allowJump.get();
        final int refY = playerPos.getY();
        blocks.sort(Comparator.comparingDouble(pos -> {
            double dx = pos.getX() + 0.5 - eyeX;
            double dy = pos.getY() + 0.5 - eyeY;
            double dz = pos.getZ() + 0.5 - eyeZ;
            double baseDist = dx * dx + dy * dy + dz * dz;
            if (penalizeUp && pos.getY() > refY) {
                baseDist += 1000.0 * (pos.getY() - refY);
            }
            return baseDist;
        }));

        blockSet.addAll(blocks);

        // Staleness backstop: a periodic rescan (>= every SCAN_INTERVAL, or
        // EMPTY_SCAN_INTERVAL ticks while idle) refreshes the cross-tick
        // aim/eval caches so any world change not caught by the
        // eye-move/tool-change/break-watch triggers is bounded to this window.
        evalMemo.clear();
        aimPointMemo.clear();
    }

    /**
     * Whether the feet-anchored scan band applies. Same gate as the depth cap and the
     * layer dwell ({@code DescentGovernor.capGoverns}), read from one place so the three
     * cannot drift apart — see {@code MinerSettings#feetBandGoverns}. Note that "is area
     * mode on?" is NOT the question: area mode has no vertical bounds of its own and
     * needs the band exactly as free mining does.
     */
    private boolean freeBandGoverns() {
        return cfg.feetBandGoverns();
    }

    /**
     * Append every mineable, in-list block of the given box to {@link #blocks}.
     *
     * <p>Split out of {@link #scanBlocks} so the band and its unbanded fallback are the
     * same code over different Y bounds — the fallback existing only to be identical to
     * what the band replaced is the whole point of it.
     */
    private void collect(int minX, int maxX, int minZ, int maxZ,
                         int loY, int hiY, boolean areaMode,
                         double extendedRangeSq, Vec3 eyePos) {
        // Hoisted out of the ~24k-cell loop (settings don't change mid-scan); the
        // area-mode distance branch was dead (`useArea && !useArea`), so the per-cell
        // distance is only needed — and only computed — in radius mode.
        ListMode mode = cfg.listMode.get();
        var wl = cfg.whitelist.get();
        var bl = cfg.blacklist.get();
        final double eyeX = eyePos.x, eyeY = eyePos.y, eyeZ = eyePos.z;
        BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();

        for (int x = minX; x <= maxX; x++) {
            for (int y = loY; y <= hiY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if (!areaMode) {
                        double cx = x + 0.5 - eyeX, cy = y + 0.5 - eyeY, cz = z + 0.5 - eyeZ;
                        if (cx * cx + cy * cy + cz * cz > extendedRangeSq) continue;
                    }

                    probe.set(x, y, z);
                    BlockState blockState = mc.level.getBlockState(probe);
                    if (blockState.isAir()) continue;
                    if (blockState.getDestroySpeed(mc.level, probe) < 0) continue;

                    if (!listAllows(mode, wl, bl, blockState.getBlock())) continue;

                    blocks.add(probe.immutable());
                }
            }
        }
    }

    // ----------------------------------------------------------- per-block facts

    /**
     * Eye-independent per-block facts, memoized: block state, hardness, tool
     * break delta/ticks and accessibility. Deliberately does NOT include the aim
     * point / eye reachability (see {@link #visibleAimPoint}) — those stay on
     * their own memo since they are consulted by callers that must not be gated
     * on breakDelta > 0 (e.g. the mine-vs-walk decision).
     */
    public BlockEval evalAt(BlockPos playerPos, BlockPos pos) {
        long key = pos.asLong();
        // Null only while the client is tearing a world down; the compare below then falls
        // through to the memo, which is exactly what a warm read did before this check
        // existed. A cold read still fails the same way it always has, one line further on.
        BlockState state = mc.level == null ? null : mc.level.getBlockState(pos);
        BlockEval e = evalMemo.get(key);
        // The memo is keyed by POSITION and nothing else, so an entry outlives the block
        // that produced it. {@link #invalidateStale} is the only thing that noticed, and it
        // watches exactly one block — the aim target — while Sweep holds the attack key
        // continuously and vanilla breaks everything the crosshair crosses, a dozen or more
        // blocks a second. Between eye moves the pool therefore keeps offering mass that is
        // already air: the sweep aims at it, vanilla's crosshair ray finds no block, and the
        // tick is censused `xtgt`. Measured 2026-08-09 over 483 windows, where BPS is
        // `19 - gated ticks` to within a tenth: with the body standing (the only other
        // trigger gone) `xtgt` runs 4.26 ticks a second against 1.56 with the body moving at
        // 3+ b/s, and those windows are the low tail of the session.
        //
        // The mirror costs as much and is harder to see: these mines refill on a timer, and
        // a refilled block whose entry still says AIR is mass no selector can reach.
        //
        // BlockStates are interned, so catching both is one chunk lookup and a reference
        // compare per candidate — and the range filter has already bounded who asks.
        if (e != null && (state == null || e.state == state)) return e;
        // Changed under us, so what can be SEEN past it changed too — the aim-point memo
        // caches AIM_MISS for a block whose occluder has just come down, which is the same
        // staleness one layer out.
        if (e != null) invalidateAround(pos);
        float hardness = state.getDestroySpeed(mc.level, pos);
        float breakDelta = state.isAir() ? 0f : state.getDestroyProgress(mc.player, mc.level, pos);
        int breakTicks = breakDelta > 0f ? BreakTiming.classify(breakDelta, mc.player.onGround()).breakTicks() : 0;
        boolean accessible = isBlockAccessible(playerPos, pos);
        e = new BlockEval(state, hardness, breakDelta, breakTicks, accessible);
        evalMemo.put(key, e);
        return e;
    }

    /** Pure geometry: can a body at {@code playerPos} work a block that high up at all. */
    public static boolean isBlockAccessible(BlockPos playerPos, BlockPos blockPos) {
        int heightDiff = blockPos.getY() - playerPos.getY();
        if (heightDiff <= 2) return true;

        double horizontalDistSq =
            (blockPos.getX() - playerPos.getX()) * (blockPos.getX() - playerPos.getX()) +
            (blockPos.getZ() - playerPos.getZ()) * (blockPos.getZ() - playerPos.getZ());

        return horizontalDistSq <= 4 && heightDiff <= 4;
    }

    // ------------------------------------------------------------ reachability

    /** Player-eye aim point for a block, memoized. */
    public Vec3 visibleAimPoint(BlockPos pos) {
        if (mc.player == null || mc.level == null) return null;
        long key = pos.asLong();
        Vec3 cached = aimPointMemo.get(key);
        if (cached != null) return cached == AIM_MISS ? null : cached;
        Vec3 result = findVisibleAimPoint(mc.player.getEyePosition(), pos);
        aimPointMemo.put(key, result == null ? AIM_MISS : result);
        return result;
    }

    /** Player-eye reachability, memoized. */
    public boolean reachableFromEye(BlockPos pos) {
        return visibleAimPoint(pos) != null;
    }

    /**
     * Smallest half-extent of the block's outline bounding box, in blocks — 0.5 for
     * any full cube, 0.25 for a skull, 0.0625 for a lever.
     *
     * <p>This is the number every absolute angular constant in the sweep silently
     * assumed to be 0.5; {@link SubCubeAimPolicy} is where that assumption is undone.
     * The SMALLEST of the three axes on purpose: the crosshair has to stay inside the
     * outline in whichever screen direction the head happens to drift, so the tightest
     * axis is the one that decides how much drift the block can absorb.
     *
     * <p>Answers 0.5 for an empty outline — a block with no outline has no aim point
     * either, so {@link #findVisibleAimPoint} has already rejected it and nothing
     * downstream will ask; returning the full-cube value keeps the fallback on the
     * untouched path rather than on the special-cased one.
     */
    public double aimHalfExtent(BlockPos pos) {
        if (mc.level == null) return SubCubeAimPolicy.FULL_CUBE_HALF;
        VoxelShape outline = mc.level.getBlockState(pos).getShape(mc.level, pos);
        if (outline.isEmpty()) return SubCubeAimPolicy.FULL_CUBE_HALF;
        double hx = (outline.max(Direction.Axis.X) - outline.min(Direction.Axis.X)) / 2.0;
        double hy = (outline.max(Direction.Axis.Y) - outline.min(Direction.Axis.Y)) / 2.0;
        double hz = (outline.max(Direction.Axis.Z) - outline.min(Direction.Axis.Z)) / 2.0;
        return Math.min(SubCubeAimPolicy.FULL_CUBE_HALF, Math.min(hx, Math.min(hy, hz)));
    }

    public boolean isBlockReachable(Vec3 eyePos, Vec3 blockCenter) {
        BlockPos pos = new BlockPos(
            (int) Math.floor(blockCenter.x),
            (int) Math.floor(blockCenter.y),
            (int) Math.floor(blockCenter.z)
        );
        return findVisibleAimPoint(eyePos, pos) != null;
    }

    /**
     * The point on the block the crosshair can actually land on, or null if
     * there is none. Tries the near-face heuristic point, the block center,
     * then every exposed face turned toward the eyes; a point qualifies only
     * when the ray from the eyes reaches this block itself (or flies clear).
     * A ray that stops in a different block would mine that block instead, so
     * "reachable through a mineable neighbour" ghosts — targets one block
     * behind a wall — are rejected outright instead of stalling the sweep.
     */
    public Vec3 findVisibleAimPoint(Vec3 eyePos, BlockPos pos) {
        List<Vec3> points = aimCandidatePoints(eyePos, pos);
        if (points == null) return null;

        // Two passes, and the split is the whole point. The crosshair ray is `range` long and
        // has to REACH the point, so a point further out than that is one the head can be
        // steered at and the crosshair can never rest on. The clip below does NOT notice: it
        // casts eye->point, whose length is whatever the point is, while getCrosshairBlock()
        // casts eye + look * range.
        //
        // So an in-range point is PREFERRED -- blockCenter is a candidate and is the FURTHEST
        // point on the block, and a block near the edge of reach used to be aimed at through
        // its centre while a face point was in range all along -- but a block with no in-range
        // point is NOT refused. Refusing it was tried and measured on 2026-08-21: it cuts the
        // shell of blocks whose box is inside `range` and whose faces are not, and at range 3.0
        // that shell is most of the outer sphere. Like-for-like it cost blk/mining-tick
        // 0.538 -> 0.289 and named breaks 0.231 -> 0.060 per mining tick, because the NAMED
        // aperture reaches a block by naming it and casts no ray at all -- the crosshair's
        // reach is not the module's reach. The park that motivated it is answered by
        // AimStallPolicy instead, which costs nothing.
        double rangeSq = cfg.range.get() * cfg.range.get();
        Vec3 fallback = null;
        for (Vec3 point : points) {
            if (!pitchWithinLimits(eyePos, point)) continue;
            // The COLLIDER raycast plus the hit==pos acceptance test (shared with
            // the off-thread stand-spot search via rayReachesTarget) already
            // rejects any occluder between the eye and the target, breakable or
            // not, exactly — no separate unbreakable pre-scan.
            if (!rayReachesTarget(mc.level, eyePos, point, pos, CollisionContext.of(mc.player))) continue;
            if (eyePos.distanceToSqr(point) <= rangeSq) return point;
            if (fallback == null) fallback = point;
        }
        return fallback;
    }

    /**
     * Why {@link #findVisibleAimPoint} refused this block — the reason it computes on
     * every call and throws away.
     *
     * <p>{@link MineGate#NO_CANDIDATE} has named its own cause since
     * {@code TargetSelector#candidateVeto}; {@link MineGate#NO_REACHABLE} never has, and
     * that asymmetry is what made the 2026-08-07 baseline unreadable. Over 3509 windows
     * {@code why nr} covered 465 of them (13 %) at 8.16 BPS against 13.94 for the rest —
     * and the face was not empty in them: 77 % carried {@code cand >= 20}. The scanner
     * finds mass, the reachability test rejects all of it, and nothing on the line says
     * which of the three refusals did it.
     *
     * <p>Deliberately re-derived rather than recorded inline: this runs only while
     * diagnostics are on, only on a tick that already found nothing, and only over the
     * nearest few blocks — the same bargain {@code findOccluder} strikes for the door probe.
     *
     * <p>Returns {@code "ok"} when the block is reachable after all, so a caller that sees
     * it knows the pool moved under it rather than that some refusal is unaccounted.
     *
     * @return {@code pdn} pitch too steep DOWN (below the eye, outside {@code max-pitch},
     *         and not the own-column dig that is exempt); {@code pup} too steep UP (outside
     *         {@code min-pitch} and not the ceiling reach); {@code occ} an occluder stops
     *         the ray short; {@code shape} the block offers no aim point at all
     */
    public String reachVeto(Vec3 eyePos, BlockPos pos) {
        if (mc.level == null || mc.player == null) return "noworld";
        List<Vec3> points = aimCandidatePoints(eyePos, pos);
        if (points == null) return "shape";

        boolean anyPitchLegal = false;
        boolean steepDown = false;
        for (Vec3 point : points) {
            if (!pitchWithinLimits(eyePos, point)) {
                // Which side of the clamp — the two want opposite fixes, and the ceiling
                // side already has its exemption (CeilingReachPolicy) while the floor side
                // has only the own-column dig.
                if (point.y < eyePos.y) steepDown = true;
                continue;
            }
            anyPitchLegal = true;
            if (rayReachesTarget(mc.level, eyePos, point, pos, CollisionContext.of(mc.player))) {
                return "ok";
            }
        }
        if (anyPitchLegal) return "occ";
        return steepDown ? "pdn" : "pup";
    }

    /**
     * Which block the eye-ray stops in on the way to {@code pos} — the block in the
     * way, the thing {@link #findVisibleAimPoint} already computes and discards.
     *
     * <p>Walks the same points in the same order and returns the first one's blocker,
     * so the door it names is the door that denied the highest-preference aim point.
     * Returns null when the block is reachable after all, when no aim point is
     * pitch-legal, or when the ray flies clear — in all three the caller has no door
     * to open and must fall through to its ordinary behaviour.
     *
     * <p>Costs one raycast per pitch-legal point and is deliberately NOT memoized:
     * {@code TargetSelector} calls it only on a dead-end tick and only for the nearest
     * few occluded blocks. See {@code TargetSelector.DOOR_PROBE_LIMIT}.
     */
    public BlockPos findOccluder(Vec3 eyePos, BlockPos pos) {
        List<Vec3> points = aimCandidatePoints(eyePos, pos);
        if (points == null) return null;

        for (Vec3 point : points) {
            if (!pitchWithinLimits(eyePos, point)) continue;
            BlockHitResult hit = mc.level.clip(new ClipContext(
                eyePos, point,
                ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE,
                CollisionContext.of(mc.player)));
            if (hit == null || hit.getType() != HitResult.Type.BLOCK) continue;
            BlockPos hitPos = hit.getBlockPos();
            if (hitPos.equals(pos)) continue;   // this point was never blocked
            return hitPos;
        }
        return null;
    }

    /**
     * The points on {@code pos} worth trying to put the crosshair on, in preference
     * order. Shared by {@link #findVisibleAimPoint} and {@link #findOccluder} so the
     * two cannot disagree about which ray was cast — the occluder reported by one has
     * to be the occluder that made the other return null, or the breakthrough opens a
     * door onto a block that was never actually blocked.
     *
     * @return null when the block is refused outright (see the own-column note below)
     */
    /**
     * Which of a block's six faces have air on the other side, indexed by
     * {@code Direction.ordinal()}.
     *
     * <p>The same exposure test {@link #aimCandidatePoints} runs and discards — it keeps the
     * {@code Vec3} and drops the {@code Direction} — hoisted so a break that has no ray can
     * still name a face a ray could have hit. See
     * {@link ru.smole.addon.feature.superminer.BreakFacePolicy}, which is where the choice
     * between the surviving faces is made.
     *
     * <p>Returns an all-false array when there is no world, which reads as "buried" and
     * sends the policy to its geometric fallback rather than to an exception.
     */
    public boolean[] exposedFaces(BlockPos pos) {
        boolean[] exposed = new boolean[BreakFacePolicy.FACES];
        if (mc.level == null || pos == null) return exposed;
        for (Direction d : Direction.values()) {
            exposed[d.ordinal()] = mc.level.getBlockState(pos.relative(d)).isAir();
        }
        return exposed;
    }

    private List<Vec3> aimCandidatePoints(Vec3 eyePos, BlockPos pos) {
        if (mc.level == null || mc.player == null) return null;

        Vec3 blockCenter = Vec3.atCenterOf(pos);
        double dx = blockCenter.x - eyePos.x;
        double dy = blockCenter.y - eyePos.y;
        double dz = blockCenter.z - eyePos.z;
        double horizontalDist = Math.sqrt(dx * dx + dz * dz);

        // No own-column rejection UPWARD. There used to be one here
        // (`dy > 0.5 && horizontalDist < 0.3`), dating from the module's first commit,
        // and it is why the block straight overhead was never broken: horizontalDist is
        // measured to the block CENTRE, and a neighbouring column's centre is never
        // within 0.3 of a player standing in its own cell, so the rule fired on the own
        // column and nowhere else — denying it an aim point before the bottom-face
        // candidate below was ever tried. It was position-dependent too, which is the
        // tell that it was never a considered rule: refused from the middle of the cell,
        // allowed from a third of a block to one side.
        //
        // What it was guarding against — a near-vertical look whose yaw carries no
        // information — is now handled where it belongs and precisely, by
        // AimConditioningPolicy: own column AND near-vertical holds the current yaw and
        // lets pitch do the work. Rejecting the target outright is strictly worse than
        // aiming at it.
        if (dy < -4.0 && horizontalDist < 0.3) return null;

        // Aim points sit 0.05 inside the face so the raycast unambiguously
        // enters the block instead of grazing a shared face plane.
        List<Vec3> points = new ArrayList<>(6);

        // Non-full-cube targets — passable plants (flowers, short grass,
        // saplings, crops, sugarcane) and slabs/stairs — have an outline
        // smaller than the 1x1x1 cell. The unit-cube face-offset points below
        // can land OUTSIDE that outline (e.g. the top-face point at y+0.95 sits
        // ABOVE a poppy's 0.625 outline), so getCrosshairBlock()'s OUTLINE
        // raycast sails past the block and the break gate never opens — short
        // plants only broke once the player backed off past ~1.5 blocks and the
        // block-centre point took over. Aim at the outline's own bounding-box
        // centre first: it is inside the (single-box) outline by construction
        // and is exactly what the crosshair must hit to break the block. Gated
        // on non-full-cube so solid mining and dig-straight-down are untouched.
        VoxelShape outline = mc.level.getBlockState(pos).getShape(mc.level, pos);
        if (!outline.isEmpty() && (
                outline.min(Direction.Axis.X) > 0.0 || outline.max(Direction.Axis.X) < 1.0 ||
                outline.min(Direction.Axis.Y) > 0.0 || outline.max(Direction.Axis.Y) < 1.0 ||
                outline.min(Direction.Axis.Z) > 0.0 || outline.max(Direction.Axis.Z) < 1.0)) {
            points.add(new Vec3(
                pos.getX() + (outline.min(Direction.Axis.X) + outline.max(Direction.Axis.X)) / 2.0,
                pos.getY() + (outline.min(Direction.Axis.Y) + outline.max(Direction.Axis.Y)) / 2.0,
                pos.getZ() + (outline.min(Direction.Axis.Z) + outline.max(Direction.Axis.Z)) / 2.0));
        }

        if (dy > 0 && horizontalDist < 1.5) {
            points.add(blockCenter.add(0, -BlockReachPolicy.AIM_FACE_INSET, 0));
        } else if (dy < -1 && horizontalDist < 1.5) {
            points.add(blockCenter.add(0, BlockReachPolicy.AIM_FACE_INSET, 0));
        }
        points.add(blockCenter);
        for (Direction d : Direction.values()) {
            Vec3 normal = new Vec3(d.getStepX(), d.getStepY(), d.getStepZ());
            if (eyePos.subtract(blockCenter).dot(normal) <= 0) continue;
            if (!mc.level.getBlockState(pos.relative(d)).isAir()) continue;
            Vec3 point = blockCenter.add(normal.scale(BlockReachPolicy.AIM_FACE_INSET));
            if (!points.contains(point)) points.add(point);
        }

        return points;
    }

    public boolean pitchWithinLimits(Vec3 eyePos, Vec3 point) {
        double dx = point.x - eyePos.x;
        double dy = point.y - eyePos.y;
        double dz = point.z - eyePos.z;
        double horizDist = Math.sqrt(dx * dx + dz * dz);
        float requiredPitch = (float) -Math.toDegrees(Math.atan2(dy, horizDist));
        // Digging straight down in your own column is a normal mining move
        // (the whole descent depends on it), but it needs pitch ~88-90 which any
        // sane max-pitch cuts off — exempt it instead of wedging on the block
        // underfoot forever.
        boolean ownColumnDig = requiredPitch > 0 && horizDist < 0.8;
        // The same move mirrored: a block two levels up is aimed at through its bottom
        // face, 0.43 above the eye and a few tenths out, so it needs a look of 55 degrees
        // or steeper — which any sane min-pitch cuts off exactly as max-pitch cuts off
        // the dig underfoot. Without this the ceiling sat in the candidate set unaimable.
        // See CeilingReachPolicy for why the bound, not the steepness, is what keeps this
        // a rule about the ceiling overhead.
        boolean ceilingReach = CeilingReachPolicy.overhead(horizDist, dy);
        return (requiredPitch <= cfg.maxPitch.get().floatValue() || ownColumnDig)
            && (requiredPitch >= cfg.minPitch.get().floatValue() || ceilingReach);
    }

    /**
     * COLLIDER raycast core shared by the main-thread {@link #findVisibleAimPoint}
     * and the off-thread stand-spot search. Casts from {@code eye} to {@code point}
     * over {@code view} and accepts when the ray reaches {@code target} itself (or
     * flies clear). The caller supplies the block view (live world on the client
     * thread, immutable snapshot on the worker) and the shape context — the player
     * on-thread, {@link CollisionContext#absent()} off-thread; for the full-cube blocks
     * mined here the two yield identical collision, so no behaviour drifts between
     * the sync and async reachability tests.
     */
    public static boolean rayReachesTarget(BlockGetter view, Vec3 eye, Vec3 point, BlockPos target, CollisionContext ctx) {
        BlockHitResult hit = view.clip(new ClipContext(
            eye, point,
            ClipContext.Block.COLLIDER,
            ClipContext.Fluid.NONE,
            ctx));
        return hit == null || hit.getType() != HitResult.Type.BLOCK || hit.getBlockPos().equals(target);
    }

    // -------------------------------------------------------------- crosshair

    /**
     * Which block the next click will actually hit.
     *
     * <p>Built from the LIVE head, not the clean driver angle. Vanilla answers
     * this from {@code mc.crosshairTarget}, a ray cast from the APPLIED
     * rotation; the driver angles are deliberately kept free of the wobble, the
     * jitter and the slew's transient lag, so a ray built from them is up to
     * ~3.6 degrees off what the player is really looking at — about a quarter of
     * a block at reach. Every consumer is a gate on vanilla's behaviour, so they
     * have to be asking about vanilla's ray, not ours.
     */
    public BlockPos getCrosshairBlock() {
        if (mc.player == null || mc.level == null) return null;

        Vec3 eyePos = mc.player.getEyePosition();
        Vec3 lookVec = getVectorForRotation(mc.player.getXRot(), mc.player.getYRot());
        Vec3 endPos = eyePos.add(lookVec.scale(cfg.range.get()));

        // OUTLINE, not COLLIDER: this is the break gate. Vanilla breaks
        // mc.crosshairTarget, an OUTLINE raycast. Passable blocks (sugarcane,
        // grass, flowers, crops, saplings) have an EMPTY collision shape, so a
        // COLLIDER ray flies straight through them and returns the block behind
        // (or null) — the gate then never sees the passable target and the attack
        // key is never held on it, so foot-level plants never break while
        // dig-straight-down (solid, full collision cube) works. OUTLINE ==
        // COLLIDER for full cubes, so normal mining and dig-down are unchanged.
        BlockHitResult hitResult = mc.level.clip(new ClipContext(
            eyePos, endPos,
            ClipContext.Block.OUTLINE,
            ClipContext.Fluid.NONE,
            mc.player
        ));

        return hitResult.getType() == HitResult.Type.BLOCK ? hitResult.getBlockPos() : null;
    }

    private static Vec3 getVectorForRotation(float pitch, float yaw) {
        float yawRad = (float) Math.toRadians(yaw);
        float pitchRad = (float) Math.toRadians(pitch);
        float cosYaw = Mth.cos(-yawRad - (float) Math.PI);
        float sinYaw = Mth.sin(-yawRad - (float) Math.PI);
        float cosPitch = -Mth.cos(-pitchRad);
        float sinPitch = Mth.sin(-pitchRad);
        return new Vec3(sinYaw * cosPitch, sinPitch, cosYaw * cosPitch);
    }
}
