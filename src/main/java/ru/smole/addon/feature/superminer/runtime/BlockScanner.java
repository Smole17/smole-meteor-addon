package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.ShapeContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.item.Item;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.world.BlockView;
import net.minecraft.world.RaycastContext;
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
    /** When the area is exhausted, rescan the range*3 cube at most this often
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
    private static final Vec3d AIM_MISS = new Vec3d(Double.NaN, Double.NaN, Double.NaN);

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
    private static final int BAND_ABOVE = CreepProbePolicy.PROBE_ABOVE;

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

    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final MinerSettings cfg;
    private final MiningArea area;

    /** The scan set. Stable identity — cleared and refilled, never replaced. */
    public final List<BlockPos> blocks = new ArrayList<>();
    public final Set<BlockPos> blockSet = new HashSet<>();

    private int scanTicks = 0;

    private final Map<Long, Vec3d> aimPointMemo = new HashMap<>();
    private final Map<Long, BlockEval> evalMemo = new HashMap<>();

    private Vec3d lastEvalEyePos;
    private Item lastHeldItem;

    /** Eye position the current scan set was collected from; see {@link #SCAN_MOVE_EPS_SQ}. */
    private Vec3d lastScanPos;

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
        if (mc.world == null) return false;
        BlockState state = mc.world.getBlockState(pos);
        return WantedBlockPolicy.wanted(false,
            state.isAir(),
            state.getHardness(mc.world, pos) < 0,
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
        if (mc.player == null || mc.world == null) return null;

        // (a) player moved enough that reachability/aim points may have shifted
        Vec3d evalEye = mc.player.getEyePos();
        if (EvalInvalidation.eyeMoved(lastEvalEyePos, evalEye, EVAL_EYE_EPS)) {
            evalMemo.clear();
            aimPointMemo.clear();
            lastEvalEyePos = evalEye;
        }
        // (b) held tool changed -> break progress per tool changed
        Item held = mc.player.getMainHandStack().getItem();
        if (held != lastHeldItem) { evalMemo.clear(); lastHeldItem = held; }
        // (c) the block we were breaking is now air -> its neighbourhood's occlusion/facts changed
        if (evalBreakWatch != null && mc.world.getBlockState(evalBreakWatch).isAir()) {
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
        return mc.player.getEyePos().squaredDistanceTo(lastScanPos) > SCAN_MOVE_EPS_SQ;
    }

    /** Scan now and restart the throttle. */
    public void rescan() {
        scanBlocks();
        scanTicks = 0;
    }

    private void scanBlocks() {
        blocks.clear();
        blockSet.clear();
        if (mc.player == null || mc.world == null) return;

        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        lastScanPos = eyePos;

        double extendedRange = cfg.range.get() * 3;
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

        // Vertical bounds. Without them Sweep scanned the whole range*3 sphere, some 27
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
            layerMaxY = Math.min(maxY, playerPos.getY() + BAND_ABOVE);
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
        // Key is computed inline (no Vec3d.ofCenter allocation per comparison).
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
                         double extendedRangeSq, Vec3d eyePos) {
        // Hoisted out of the ~24k-cell loop (settings don't change mid-scan); the
        // area-mode distance branch was dead (`useArea && !useArea`), so the per-cell
        // distance is only needed — and only computed — in radius mode.
        ListMode mode = cfg.listMode.get();
        var wl = cfg.whitelist.get();
        var bl = cfg.blacklist.get();
        final double eyeX = eyePos.x, eyeY = eyePos.y, eyeZ = eyePos.z;
        BlockPos.Mutable probe = new BlockPos.Mutable();

        for (int x = minX; x <= maxX; x++) {
            for (int y = loY; y <= hiY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if (!areaMode) {
                        double cx = x + 0.5 - eyeX, cy = y + 0.5 - eyeY, cz = z + 0.5 - eyeZ;
                        if (cx * cx + cy * cy + cz * cz > extendedRangeSq) continue;
                    }

                    probe.set(x, y, z);
                    BlockState blockState = mc.world.getBlockState(probe);
                    if (blockState.isAir()) continue;
                    if (blockState.getHardness(mc.world, probe) < 0) continue;

                    if (!listAllows(mode, wl, bl, blockState.getBlock())) continue;

                    blocks.add(probe.toImmutable());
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
        BlockEval e = evalMemo.get(key);
        if (e != null) return e;
        BlockState state = mc.world.getBlockState(pos);
        float hardness = state.getHardness(mc.world, pos);
        float breakDelta = state.isAir() ? 0f : state.calcBlockBreakingDelta(mc.player, mc.world, pos);
        int breakTicks = breakDelta > 0f ? BreakTiming.classify(breakDelta, mc.player.isOnGround()).breakTicks() : 0;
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
    public Vec3d visibleAimPoint(BlockPos pos) {
        if (mc.player == null || mc.world == null) return null;
        long key = pos.asLong();
        Vec3d cached = aimPointMemo.get(key);
        if (cached != null) return cached == AIM_MISS ? null : cached;
        Vec3d result = findVisibleAimPoint(mc.player.getEyePos(), pos);
        aimPointMemo.put(key, result == null ? AIM_MISS : result);
        return result;
    }

    /** Player-eye reachability, memoized. */
    public boolean reachableFromEye(BlockPos pos) {
        return visibleAimPoint(pos) != null;
    }

    public boolean isBlockReachable(Vec3d eyePos, Vec3d blockCenter) {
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
    public Vec3d findVisibleAimPoint(Vec3d eyePos, BlockPos pos) {
        List<Vec3d> points = aimCandidatePoints(eyePos, pos);
        if (points == null) return null;

        for (Vec3d point : points) {
            if (!pitchWithinLimits(eyePos, point)) continue;
            // The COLLIDER raycast plus the hit==pos acceptance test (shared with
            // the off-thread stand-spot search via rayReachesTarget) already
            // rejects any occluder between the eye and the target, breakable or
            // not, exactly — no separate unbreakable pre-scan.
            if (rayReachesTarget(mc.world, eyePos, point, pos, ShapeContext.of(mc.player))) {
                return point;
            }
        }
        return null;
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
    public BlockPos findOccluder(Vec3d eyePos, BlockPos pos) {
        List<Vec3d> points = aimCandidatePoints(eyePos, pos);
        if (points == null) return null;

        for (Vec3d point : points) {
            if (!pitchWithinLimits(eyePos, point)) continue;
            BlockHitResult hit = mc.world.raycast(new RaycastContext(
                eyePos, point,
                RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.NONE,
                ShapeContext.of(mc.player)));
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
    private List<Vec3d> aimCandidatePoints(Vec3d eyePos, BlockPos pos) {
        if (mc.world == null || mc.player == null) return null;

        Vec3d blockCenter = Vec3d.ofCenter(pos);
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
        List<Vec3d> points = new ArrayList<>(6);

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
        VoxelShape outline = mc.world.getBlockState(pos).getOutlineShape(mc.world, pos);
        if (!outline.isEmpty() && (
                outline.getMin(Direction.Axis.X) > 0.0 || outline.getMax(Direction.Axis.X) < 1.0 ||
                outline.getMin(Direction.Axis.Y) > 0.0 || outline.getMax(Direction.Axis.Y) < 1.0 ||
                outline.getMin(Direction.Axis.Z) > 0.0 || outline.getMax(Direction.Axis.Z) < 1.0)) {
            points.add(new Vec3d(
                pos.getX() + (outline.getMin(Direction.Axis.X) + outline.getMax(Direction.Axis.X)) / 2.0,
                pos.getY() + (outline.getMin(Direction.Axis.Y) + outline.getMax(Direction.Axis.Y)) / 2.0,
                pos.getZ() + (outline.getMin(Direction.Axis.Z) + outline.getMax(Direction.Axis.Z)) / 2.0));
        }

        if (dy > 0 && horizontalDist < 1.5) {
            points.add(blockCenter.add(0, -0.45, 0));
        } else if (dy < -1 && horizontalDist < 1.5) {
            points.add(blockCenter.add(0, 0.45, 0));
        }
        points.add(blockCenter);
        for (Direction d : Direction.values()) {
            Vec3d normal = new Vec3d(d.getOffsetX(), d.getOffsetY(), d.getOffsetZ());
            if (eyePos.subtract(blockCenter).dotProduct(normal) <= 0) continue;
            if (!mc.world.getBlockState(pos.offset(d)).isAir()) continue;
            Vec3d point = blockCenter.add(normal.multiply(0.45));
            if (!points.contains(point)) points.add(point);
        }

        return points;
    }

    public boolean pitchWithinLimits(Vec3d eyePos, Vec3d point) {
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
     * on-thread, {@link ShapeContext#absent()} off-thread; for the full-cube blocks
     * mined here the two yield identical collision, so no behaviour drifts between
     * the sync and async reachability tests.
     */
    public static boolean rayReachesTarget(BlockView view, Vec3d eye, Vec3d point, BlockPos target, ShapeContext ctx) {
        BlockHitResult hit = view.raycast(new RaycastContext(
            eye, point,
            RaycastContext.ShapeType.COLLIDER,
            RaycastContext.FluidHandling.NONE,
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
        if (mc.player == null || mc.world == null) return null;

        Vec3d eyePos = mc.player.getEyePos();
        Vec3d lookVec = getVectorForRotation(mc.player.getPitch(), mc.player.getYaw());
        Vec3d endPos = eyePos.add(lookVec.multiply(cfg.range.get()));

        // OUTLINE, not COLLIDER: this is the break gate. Vanilla breaks
        // mc.crosshairTarget, an OUTLINE raycast. Passable blocks (sugarcane,
        // grass, flowers, crops, saplings) have an EMPTY collision shape, so a
        // COLLIDER ray flies straight through them and returns the block behind
        // (or null) — the gate then never sees the passable target and the attack
        // key is never held on it, so foot-level plants never break while
        // dig-straight-down (solid, full collision cube) works. OUTLINE ==
        // COLLIDER for full cubes, so normal mining and dig-down are unchanged.
        BlockHitResult hitResult = mc.world.raycast(new RaycastContext(
            eyePos, endPos,
            RaycastContext.ShapeType.OUTLINE,
            RaycastContext.FluidHandling.NONE,
            mc.player
        ));

        return hitResult.getType() == HitResult.Type.BLOCK ? hitResult.getBlockPos() : null;
    }

    private static Vec3d getVectorForRotation(float pitch, float yaw) {
        float yawRad = (float) Math.toRadians(yaw);
        float pitchRad = (float) Math.toRadians(pitch);
        float cosYaw = MathHelper.cos(-yawRad - (float) Math.PI);
        float sinYaw = MathHelper.sin(-yawRad - (float) Math.PI);
        float cosPitch = -MathHelper.cos(-pitchRad);
        float sinPitch = MathHelper.sin(-pitchRad);
        return new Vec3d(sinYaw * cosPitch, sinPitch, cosYaw * cosPitch);
    }
}
