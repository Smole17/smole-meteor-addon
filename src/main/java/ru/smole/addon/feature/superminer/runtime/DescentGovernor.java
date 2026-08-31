package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import ru.smole.addon.feature.superminer.BlockReachPolicy;
import ru.smole.addon.feature.superminer.*;

import java.util.function.BooleanSupplier;

public final class DescentGovernor {

    static final int DESCEND_FLOOR_SOLID_MIN = 3;
    private static final int DESCEND_COMMIT_TICKS = 30;

    private final Minecraft mc = Minecraft.getInstance();
    private final MinerSettings cfg;
    private final BlockScanner scanner;
    private final BooleanSupplier mining;
    private BooleanSupplier ascending = () -> false;
    private BooleanSupplier walkHolding = () -> false;

    private int cycleTopY = Integer.MIN_VALUE;

    private int dwellFeetY = Integer.MIN_VALUE;
    private int layerAgeTicks = 0;

    private int commitTicks = 0;
    private int commitFeetY = Integer.MIN_VALUE;

    private boolean relocationSettling = false;

    private boolean descendNowTick = false, descendNowValid = false;
    private boolean cappedTick = false, cappedValid = false;
    private boolean dwellingTick = false, dwellingValid = false;
    private boolean stepDwellingTick = false, stepDwellingValid = false;
    private int upperReachableTick = 0;
    private boolean upperReachableValid = false;

    public DescentGovernor(MinerSettings cfg, BlockScanner scanner, BooleanSupplier mining) {
        this.cfg = cfg;
        this.scanner = scanner;
        this.mining = mining;
    }

    public void bindAscent(BooleanSupplier ascending) {
        this.ascending = ascending;
    }

    public void bindWalkHold(BooleanSupplier walkHolding) {
        this.walkHolding = walkHolding;
    }

    public boolean walkHeld() {
        return walkHolding.getAsBoolean();
    }

    /** Was a setting. Blocks that may be left on a layer before the descent is allowed. */
    public static final int DESCEND_LEFTOVER_MAX = 0;

    /** Was a setting. Ticks a layer is held before the descent may take it. */
    public static final int LAYER_DWELL_TICKS = 60;

    private int leftoverMax() {
        return DESCEND_LEFTOVER_MAX;
    }

    public void reset(int feetY) {
        descendNowValid = cappedValid = dwellingValid = upperReachableValid = false;
        stepDwellingValid = false;
        commitTicks = 0;
        commitFeetY = Integer.MIN_VALUE;
        cycleTopY = feetY;
        dwellFeetY = cycleTopY;
        layerAgeTicks = 0;
        relocationSettling = false;
    }

    public void onRelocated(int feetY) {
        descendNowValid = cappedValid = dwellingValid = upperReachableValid = false;
        stepDwellingValid = false;
        commitTicks = 0;
        commitFeetY = feetY;
        cycleTopY = feetY;
        dwellFeetY = feetY;
        layerAgeTicks = servedDwell();
        relocationSettling = true;
    }

    private int servedDwell() {
        return Math.max(LAYER_DWELL_TICKS, LayerDwellPolicy.BURST_GAP_TICKS);
    }

    public void tick() {
        descendNowValid = cappedValid = dwellingValid = upperReachableValid = false;
        stepDwellingValid = false;
        if (mc.player == null) return;

        int feetY = mc.player.blockPosition().getY();

        if (feetY != commitFeetY) {
            commitFeetY = feetY;
            commitTicks = 0;
        } else if (commitTicks > 0) {
            commitTicks--;
        }

        boolean settling = relocationSettling;
        if (settling) {
            layerAgeTicks = Math.max(layerAgeTicks, servedDwell());
            dwellFeetY = feetY;
            if (mc.player.onGround()) relocationSettling = false;
        } else {
            layerAgeTicks = LayerDwellPolicy.track(feetY, dwellFeetY, layerAgeTicks);
            dwellFeetY = feetY;
        }

        if (settling || cycleTopY == Integer.MIN_VALUE) {
            cycleTopY = feetY;
        } else {
            int slideDepth = capGoverns() ? cfg.maxDescentDepth.get() : 0;
            cycleTopY = DescentDepthPolicy.trackTop(feetY, cycleTopY, slideDepth);
        }
    }

    public int cycleTopY() {
        return cycleTopY;
    }

    public int layerAgeTicks() {
        return layerAgeTicks;
    }

    private boolean capGoverns() {
        return cfg.feetBandGoverns();
    }

    public boolean floorAllowed(BlockPos walkTarget) {
        if (mc.player == null) return true;
        if (ascending.getAsBoolean()) return false;
        double gate = cfg.nearMassGate();
        double distSq = walkTarget == null ? 0.0
            : mc.player.getEyePosition().distanceToSqr(Vec3.atCenterOf(walkTarget));
        boolean topDownAllows = DigDownPolicy.allowed(
            mc.player.blockPosition().getY(),
            walkTarget != null,
            walkTarget == null ? 0 : walkTarget.getY(),
            distSq,
            gate * gate);
        return DescentDepthPolicy.floorAllowed(
            capped(), dwelling(), walkHeld(), descendNow(), topDownAllows);
    }

    public boolean descendNow() {
        if (descendNowValid) return descendNowTick;
        descendNowValid = true;
        if (capped() || dwelling() || walkHeld()) {
            commitTicks = 0;
            return descendNowTick = false;
        }
        if (computeDescendNow()) {
            if (mining.getAsBoolean()) commitTicks = DESCEND_COMMIT_TICKS;
            descendNowTick = true;
        } else {
            descendNowTick = commitTicks > 0;
        }
        return descendNowTick;
    }

    public int upperReachableCount() {
        return upperReachable();
    }

    private int upperReachable() {
        if (upperReachableValid) return upperReachableTick;
        upperReachableValid = true;
        upperReachableTick = computeUpperReachable();
        return upperReachableTick;
    }

    private int computeUpperReachable() {
        if (mc.player == null || mc.level == null || scanner.isEmpty()) return 0;
        Vec3 eyePos = mc.player.getEyePosition();
        BlockPos playerPos = mc.player.blockPosition();
        double rangeSq = cfg.range.get() * cfg.range.get();

        int cap = leftoverMax();
        int n = 0;
        for (BlockPos pos : scanner.blocks) {
            if (pos.getY() < playerPos.getY()) continue;
            if (BlockReachPolicy.nearestDistSq(eyePos.x, eyePos.y, eyePos.z,
                    pos.getX(), pos.getY(), pos.getZ()) > rangeSq) continue;
            BlockEval e = scanner.evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0 || e.breakDelta <= 0f) continue;
            if (!e.accessible || !scanner.reachableFromEye(pos)) continue;
            if (++n > cap) return n;
        }
        return n;
    }

    private boolean computeDescendNow() {
        if (cfg.mineMode.get() != MineMode.Sweep) return false;
        if (mc.player == null || mc.level == null || scanner.isEmpty()) return false;

        BlockPos playerPos = mc.player.blockPosition();

        if (capped()) return false;

        if (upperReachable() > leftoverMax()) return false;

        int floorMass = 0;
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int depth = 1; depth <= DESCEND_FLOOR_SOLID_MIN; depth++) {
            m.set(playerPos.getX(), playerPos.getY() - depth, playerPos.getZ());
            if (!scanner.contains(m)) break;
            BlockState bs = mc.level.getBlockState(m);
            if (bs.isAir() || !bs.getFluidState().isEmpty()
                    || bs.getDestroySpeed(mc.level, m) < 0) break;
            floorMass++;
        }

        return LayerDescentPolicy.descendNow(
            upperReachable(), floorMass, leftoverMax(), DESCEND_FLOOR_SOLID_MIN);
    }

    public boolean capped() {
        if (cappedValid) return cappedTick;
        cappedValid = true;
        cappedTick = computeCapped();
        return cappedTick;
    }

    private boolean computeCapped() {
        if (mc.player == null) return false;
        if (!capGoverns()) return false;
        int maxDepth = cfg.maxDescentDepth.get();
        if (maxDepth <= 0 || cycleTopY == Integer.MIN_VALUE) return false;
        int feetY = mc.player.blockPosition().getY();
        return DescentDepthPolicy.capped(feetY, cycleTopY, maxDepth,
            massAbove(DescentDepthPolicy.starvationProbeY(feetY, cycleTopY, maxDepth)));
    }

    public boolean dwelling() {
        if (dwellingValid) return dwellingTick;
        dwellingValid = true;
        dwellingTick = computeDwelling();
        return dwellingTick;
    }

    /**
     * The pace the BODY obeys before it may walk itself down a layer — {@link #dwelling} is
     * the pace the sinking COLUMN obeys, and since 2026-08-04 those have been two different
     * descents.
     *
     * <p>Read by {@code StepDownPolicy#mayMineFooting} and {@code StepDownPolicy#mayAdvance}
     * and by nothing else. Every other consumer of a layer clock — {@link #floorAllowed},
     * {@link #descendNow}, the ascent's rule-1 hysteresis — keeps {@link #dwelling}
     * untouched, deliberately: lengthening the clock the ascent reads would suppress the one
     * thing that recovers a layer, and the reported session already climbed only five layers
     * against twenty-nine lost.
     *
     * <p>Memoized per tick like every other decision here; the mass behind it is memoized by
     * the ascent for the same tick, so asking costs one pass over the scan set at most.
     */
    public boolean stepDwelling() {
        if (stepDwellingValid) return stepDwellingTick;
        stepDwellingValid = true;
        stepDwellingTick = computeStepDwelling();
        return stepDwellingTick;
    }

    private boolean computeStepDwelling() {
        if (mc.player == null) return false;
        if (!capGoverns()) return false;
        return StepPacePolicy.held(layerAgeTicks, LAYER_DWELL_TICKS,
            dwelling(), walkHeld());
    }

    private boolean computeDwelling() {
        if (mc.player == null) return false;
        if (!capGoverns()) return false;
        int dwell = LAYER_DWELL_TICKS;
        if (dwell <= 0) return false;
        return LayerDwellPolicy.held(layerAgeTicks, dwell,
            upperReachable() > leftoverMax());
    }

    private boolean massAbove(int y) {
        for (BlockPos pos : scanner.blocks) {
            if (pos.getY() > y) return true;
        }
        return false;
    }
}
