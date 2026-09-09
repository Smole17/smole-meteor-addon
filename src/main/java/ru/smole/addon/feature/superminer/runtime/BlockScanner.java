package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.Item;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import ru.smole.addon.feature.superminer.ScanBandPolicy;
import ru.smole.addon.feature.superminer.*;
import ru.smole.addon.feature.superminer.runtime.ServerAim;

import java.util.*;
import java.util.function.LongPredicate;

public final class BlockScanner {

    private static final int SCAN_INTERVAL = 10;
    private static final int EMPTY_SCAN_INTERVAL = 5;
    private static final double SCAN_MOVE_EPS_SQ = 2.25;
    private static final double EVAL_EYE_EPS = 0.25;
    private static final Vec3 AIM_MISS = new Vec3(Double.NaN, Double.NaN, Double.NaN);

    private static final int BAND_ABOVE_MIN = CreepProbePolicy.PROBE_ABOVE;

    private static final int BAND_BELOW = DescentGovernor.DESCEND_FLOOR_SOLID_MIN;

    private final Minecraft mc = Minecraft.getInstance();
    private final MinerSettings cfg;
    private final MiningArea area;

    public final List<BlockPos> blocks = new ArrayList<>();
    public final Set<BlockPos> blockSet = new HashSet<>();

    private int scanTicks = 0;

    private final Map<Long, Vec3> aimPointMemo = new HashMap<>();
    private final Map<Long, BlockEval> evalMemo = new HashMap<>();

    private Vec3 lastEvalEyePos;
    private Item lastHeldItem;

    private Vec3 lastScanPos;

    public BlockPos evalBreakWatch;

    /**
     * What the breaks say, where the tool is wrong. {@link BlockEval#breakTicks} is the
     * client's own grind model, and a mine plugin that takes the block off the start packet
     * makes it fiction; every policy keyed on break time reads through this instead.
     */
    private final BreakGrantWatch grants = new BreakGrantWatch();

    /**
     * A veto over positions the list and the area would otherwise want. The forager puts
     * its trees behind it — a regenerating tree's logs are ordinary logs to the filter.
     * Keys are {@code BlockPos.asLong}. Consulted by the scan AND by {@link #wantedAt},
     * because the break driver holds the attack on whatever wanted block the crosshair
     * rests on, and the head crosses neighbours on its way to the target.
     */
    private LongPredicate gate = key -> true;

    public void setGate(LongPredicate gate) {
        this.gate = gate == null ? key -> true : gate;
    }

    public BlockScanner(MinerSettings cfg, MiningArea area) {
        this.cfg = cfg;
        this.area = area;
    }

    public BreakGrantWatch grants() {
        return grants;
    }

    /** The registry id of a block, the key {@link #grants} learns per block type. */
    public static int typeKey(BlockState state) {
        return BuiltInRegistries.BLOCK.getId(state.getBlock());
    }

    /**
     * Ticks to plan for on this block: the tool's answer, or the shorter one the breaks
     * themselves have proven. Left alone when the tool cannot touch the block at all —
     * a zero there means "no", not "instantly".
     */
    public int grantedBreakTicks(BlockEval e) {
        if (e == null || e.state == null || e.breakTicks <= 0) return e == null ? 0 : e.breakTicks;
        return grants.effective(typeKey(e.state), e.breakTicks);
    }

    public void reset() {
        grants.reset();
        blocks.clear();
        blockSet.clear();
        scanTicks = SCAN_INTERVAL;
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

    public boolean wantedAt(BlockPos pos) {
        if (!gate.test(pos.asLong())) return false;
        if (blockSet.contains(pos)) return true;
        if (mc.level == null) return false;
        BlockState state = mc.level.getBlockState(pos);
        return WantedBlockPolicy.wanted(false,
            state.isAir(),
            state.getDestroySpeed(mc.level, pos) < 0,
            listAllows(state.getBlock()),
            area.contains(pos));
    }

    public boolean insideArea(BlockPos pos) {
        return area.contains(pos);
    }

    private boolean listAllows(Block block) {
        return listAllows(cfg.listMode.get(), cfg.whitelist.get(), cfg.blacklist.get(), block);
    }

    private static boolean listAllows(ListMode mode, List<Block> wl, List<Block> bl, Block block) {
        if (mode == ListMode.Whitelist) return wl.contains(block);
        if (mode == ListMode.Blacklist) return !bl.contains(block);
        return true;
    }

    public BlockPos invalidateStale() {
        if (mc.player == null || mc.level == null) return null;

        Vec3 evalEye = mc.player.getEyePosition();
        if (EvalInvalidation.eyeMoved(lastEvalEyePos, evalEye, EVAL_EYE_EPS)) {
            evalMemo.clear();
            aimPointMemo.clear();
            lastEvalEyePos = evalEye;
        }
        Item held = mc.player.getMainHandItem().getItem();
        if (held != lastHeldItem) { evalMemo.clear(); lastHeldItem = held; }
        if (evalBreakWatch != null && mc.level.getBlockState(evalBreakWatch).isAir()) {
            BlockPos broke = evalBreakWatch;
            invalidateAround(broke);
            evalBreakWatch = null;
            return broke;
        }
        return null;
    }

    public void invalidateAround(BlockPos p) {
        for (long k : EvalInvalidation.neighborhoodKeys(p, 1)) {
            evalMemo.remove(k);
            aimPointMemo.remove(k);
        }
    }

    public void tickScan() {
        scanTicks++;
        if (scanTicks >= SCAN_INTERVAL
                || (blocks.isEmpty() && scanTicks >= EMPTY_SCAN_INTERVAL)
                || movedSinceScan()) {
            rescan();
        }
    }

    private boolean movedSinceScan() {
        if (lastScanPos == null || mc.player == null) return false;
        return mc.player.getEyePosition().distanceToSqr(lastScanPos) > SCAN_MOVE_EPS_SQ;
    }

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

        int layerMinY = minY;
        int layerMaxY = maxY;
        boolean banded = false;
        if (freeBandGoverns()) {
            layerMinY = Math.max(minY, playerPos.getY() - BAND_BELOW);
            int bandAbove = ScanBandPolicy.above(
                cfg.scanHeight.get(), BAND_ABOVE_MIN, cfg.maxDescentDepth.get());
            layerMaxY = Math.min(maxY, playerPos.getY() + bandAbove);
            banded = true;
        }

        boolean areaMode = cfg.useArea.get();

        collect(minX, maxX, minZ, maxZ, layerMinY, layerMaxY, areaMode, extendedRangeSq, eyePos);

        if (banded && blocks.isEmpty()) {
            collect(minX, maxX, minZ, maxZ, minY, maxY, areaMode, extendedRangeSq, eyePos);
        }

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

        evalMemo.clear();
        aimPointMemo.clear();
    }

    private boolean freeBandGoverns() {
        return cfg.feetBandGoverns();
    }

    private void collect(int minX, int maxX, int minZ, int maxZ,
                         int loY, int hiY, boolean areaMode,
                         double extendedRangeSq, Vec3 eyePos) {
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
                    if (!gate.test(probe.asLong())) continue;

                    blocks.add(probe.immutable());
                }
            }
        }
    }

    public BlockEval evalAt(BlockPos playerPos, BlockPos pos) {
        long key = pos.asLong();
        BlockState state = mc.level == null ? null : mc.level.getBlockState(pos);
        BlockEval e = evalMemo.get(key);
        if (e != null && (state == null || e.state == state)) return e;
        if (e != null) invalidateAround(pos);
        float hardness = state.getDestroySpeed(mc.level, pos);
        float breakDelta = state.isAir() ? 0f : state.getDestroyProgress(mc.player, mc.level, pos);
        int breakTicks = breakDelta > 0f ? BreakTiming.classify(breakDelta, mc.player.onGround()).breakTicks() : 0;
        boolean accessible = isBlockAccessible(playerPos, pos);
        e = new BlockEval(state, hardness, breakDelta, breakTicks, accessible);
        evalMemo.put(key, e);
        return e;
    }

    public static boolean isBlockAccessible(BlockPos playerPos, BlockPos blockPos) {
        int heightDiff = blockPos.getY() - playerPos.getY();
        if (heightDiff <= 2) return true;

        double horizontalDistSq =
            (blockPos.getX() - playerPos.getX()) * (blockPos.getX() - playerPos.getX()) +
            (blockPos.getZ() - playerPos.getZ()) * (blockPos.getZ() - playerPos.getZ());

        return horizontalDistSq <= 4 && heightDiff <= 4;
    }

    public Vec3 visibleAimPoint(BlockPos pos) {
        if (mc.player == null || mc.level == null) return null;
        long key = pos.asLong();
        Vec3 cached = aimPointMemo.get(key);
        if (cached != null) return cached == AIM_MISS ? null : cached;
        Vec3 result = findVisibleAimPoint(mc.player.getEyePosition(), pos);
        aimPointMemo.put(key, result == null ? AIM_MISS : result);
        return result;
    }

    public boolean reachableFromEye(BlockPos pos) {
        return visibleAimPoint(pos) != null;
    }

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

    public Vec3 findVisibleAimPoint(Vec3 eyePos, BlockPos pos) {
        List<Vec3> points = aimCandidatePoints(eyePos, pos);
        if (points == null) return null;

        double rangeSq = cfg.range.get() * cfg.range.get();
        Vec3 fallback = null;
        for (Vec3 point : points) {
            if (!pitchWithinLimits(eyePos, point)) continue;
            if (!rayReachesTarget(mc.level, eyePos, point, pos, CollisionContext.of(mc.player))) continue;
            if (eyePos.distanceToSqr(point) <= rangeSq) return point;
            if (fallback == null) fallback = point;
        }
        return fallback;
    }

    public String reachVeto(Vec3 eyePos, BlockPos pos) {
        if (mc.level == null || mc.player == null) return "noworld";
        List<Vec3> points = aimCandidatePoints(eyePos, pos);
        if (points == null) return "shape";

        boolean anyPitchLegal = false;
        boolean steepDown = false;
        for (Vec3 point : points) {
            if (!pitchWithinLimits(eyePos, point)) {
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
            if (hitPos.equals(pos)) continue;
            return hitPos;
        }
        return null;
    }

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

        if (dy < -4.0 && horizontalDist < 0.3) return null;

        List<Vec3> points = new ArrayList<>(6);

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
        boolean ownColumnDig = requiredPitch > 0 && horizDist < 0.8;
        boolean ceilingReach = CeilingReachPolicy.overhead(horizDist, dy);
        return (requiredPitch <= cfg.maxPitch.get().floatValue() || ownColumnDig)
            && (requiredPitch >= cfg.minPitch.get().floatValue() || ceilingReach);
    }

    public static boolean rayReachesTarget(BlockGetter view, Vec3 eye, Vec3 point, BlockPos target, CollisionContext ctx) {
        BlockHitResult hit = view.clip(new ClipContext(
            eye, point,
            ClipContext.Block.COLLIDER,
            ClipContext.Fluid.NONE,
            ctx));
        return hit == null || hit.getType() != HitResult.Type.BLOCK || hit.getBlockPos().equals(target);
    }

    /**
     * The block the miner is aiming at, and the face it would hit.
     *
     * <p>Cast from {@link ServerAim} rather than from the player, because in Silent the
     * player's rotation is the human's camera and has nothing to do with where the miner
     * is working. In Client mode {@code ServerAim} is inactive and hands back exactly the
     * player rotation this used to read.
     */
    public BlockHitResult getAimHit() {
        if (mc.player == null || mc.level == null) return null;

        Vec3 eyePos = mc.player.getEyePosition();
        Vec3 lookVec = getVectorForRotation(
            ServerAim.pitch(mc.player.getXRot()),
            ServerAim.yaw(mc.player.getYRot()));
        Vec3 endPos = eyePos.add(lookVec.scale(cfg.range.get()));

        BlockHitResult hitResult = mc.level.clip(new ClipContext(
            eyePos, endPos,
            ClipContext.Block.OUTLINE,
            ClipContext.Fluid.NONE,
            mc.player
        ));

        return hitResult.getType() == HitResult.Type.BLOCK ? hitResult : null;
    }

    public BlockPos getCrosshairBlock() {
        BlockHitResult hit = getAimHit();
        return hit == null ? null : hit.getBlockPos();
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
