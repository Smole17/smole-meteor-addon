package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.BlockTags;
import ru.smole.addon.feature.superminer.AscentRoutePolicy;
import ru.smole.addon.feature.superminer.LadderRoutePolicy;
import ru.smole.addon.feature.superminer.AscentStepPolicy;
import ru.smole.addon.feature.superminer.VerticalChoicePolicy;
import ru.smole.addon.pathfinder.MovementHelper;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.function.BooleanSupplier;

public final class AscentGovernor {

    private static final int CARVE_COMMIT_TICKS = 60;

    private static final int CARVE_COOLDOWN_TICKS = 100;

    private static final int BAND_LAYERS = 2;

    private static final int LADDER_MAX_RISE = 8;

    private final Minecraft mc = Minecraft.getInstance();
    private final MinerSettings cfg;
    private final BlockScanner scanner;
    private final DescentGovernor descent;
    private final MinerDiagnostics diag;
    private final BooleanSupplier mining;

    private BlockPos step = null;
    private int commitTicks = 0;

    private final Map<Long, Integer> cooldowns = new HashMap<>();

    private Carve carveTick = null;
    private boolean carveValid = false;
    private boolean armedTick = false;
    private String reasonTick = AscentStepPolicy.OFF;
    int massUpTick = 0, massHereTick = 0, massDownTick = 0;
    private boolean massValid = false;

    public AscentGovernor(MinerSettings cfg, BlockScanner scanner, DescentGovernor descent,
                          MinerDiagnostics diag, BooleanSupplier mining) {
        this.cfg = cfg;
        this.scanner = scanner;
        this.descent = descent;
        this.diag = diag;
        this.mining = mining;
    }

    public record Carve(BlockPos step, BlockPos landingLow, BlockPos landingHigh,
                        BlockPos headroom, int remaining, boolean ladder) {

        public boolean isCarveCell(BlockPos p) {
            if (ladder) return false;
            return p.equals(landingLow) || p.equals(landingHigh) || p.equals(headroom);
        }

        public boolean protects(BlockPos p) {
            if (!ladder) return p.equals(step);
            return LadderRoutePolicy.onRungs(step.getX(), step.getY(), step.getZ(),
                landingHigh.getY(), p.getX(), p.getY(), p.getZ());
        }
    }

    public void reset() {
        clearCarve();
        cooldowns.clear();
        carveValid = massValid = false;
        massUpTick = massHereTick = massDownTick = 0;
        publishMass();
        diag.ascState = AscentStepPolicy.OFF;
    }

    public void onRelocated() {
        reset();
    }

    public void tick() {
        carveValid = massValid = false;
        ageCooldowns();

        if (commitTicks > 0 && --commitTicks == 0) {
            abandon();
        }

        carve();
    }

    public boolean ascendNow() {
        return carve() != null;
    }

    public Carve carve() {
        if (carveValid) return carveTick;
        carveValid = true;
        armedTick = false;
        reasonTick = AscentStepPolicy.OFF;
        carveTick = compute();
        diag.ascState = word();
        return carveTick;
    }

    private Carve compute() {
        if (mc.player == null || mc.level == null) return null;
        if (!cfg.climbSteps.get() || !cfg.feetBandGoverns()) {
            reasonTick = AscentStepPolicy.OFF_CFG;
            return null;
        }
        if (!mining.getAsBoolean()) {
            reasonTick = AscentStepPolicy.OFF_STATE;
            return null;
        }
        if (!cfg.creepIntoWall.get() || cfg.pauseMiningWhileMoving.get()) {
            reasonTick = AscentStepPolicy.OFF_CREEP;
            return null;
        }

        BlockPos feet = mc.player.blockPosition();

        if (step != null) {
            if (!stillAhead(feet)) {
                reasonTick = AscentStepPolicy.OFF_DRIFT;
                dropCarve();
                return null;
            }
            Carve held = probeAt(feet, step);
            if (held != null) return held;
            armedTick = true;
            abandon();
            return null;
        }

        measureMass();
        int depth = descent.cycleTopY() == Integer.MIN_VALUE
            ? 0
            : descent.cycleTopY() - feet.getY();
        boolean dwelling = descent.dwelling();
        armedTick = VerticalChoicePolicy.choose(dwelling, descent.capped(), descent.descendNow(),
            depth, massUpTick, massHereTick, massDownTick) == VerticalChoicePolicy.Choice.UP;
        if (!armedTick) {
            reasonTick = VerticalChoicePolicy.refusalWord(dwelling, depth);
            return null;
        }

        Direction[] order = routeOrder();

        boolean[] ladders = new boolean[order.length];
        for (int i = 0; i < order.length; i++) {
            BlockPos cand = feet.relative(order[i]);
            if (cooldowns.containsKey(cand.asLong())) continue;
            ladders[i] = ladderViable(cand);
        }
        int ladderIdx = LadderRoutePolicy.best(ladders);
        if (ladderIdx >= 0) {
            BlockPos lad = feet.relative(order[ladderIdx]);
            step = lad;
            commitTicks = CARVE_COMMIT_TICKS;
            int top = ladderRise(lad) - 1;
            return new Carve(lad, lad, lad.above(Math.max(top, 0)), feet.above(2), 0, true);
        }

        AscentRoutePolicy.RouteOutcome[] outcomes = new AscentRoutePolicy.RouteOutcome[order.length];
        int[] remaining = new int[order.length];
        BlockPos[] cands = new BlockPos[order.length];
        Carve[] carves = new Carve[order.length];
        for (int i = 0; i < order.length; i++) {
            BlockPos cand = feet.relative(order[i]);
            cands[i] = cand;
            if (cooldowns.containsKey(cand.asLong())) {
                outcomes[i] = AscentRoutePolicy.RouteOutcome.COOLED;
                continue;
            }
            Carve c = probeAt(feet, cand);
            if (c == null) {
                outcomes[i] = AscentRoutePolicy.RouteOutcome.UNCARVABLE;
                continue;
            }
            outcomes[i] = AscentRoutePolicy.RouteOutcome.VIABLE;
            remaining[i] = c.remaining();
            carves[i] = c;
            if (c.remaining() == 0) break;
        }

        int chosen = AscentRoutePolicy.bestRoute(outcomes, remaining);
        if (chosen == -1) {
            String refusal = AscentRoutePolicy.routeRefusal(outcomes);
            if (refusal != null) {
                armedTick = false;
                reasonTick = refusal;
            }
            return null;
        }

        step = cands[chosen];
        commitTicks = CARVE_COMMIT_TICKS;
        return carves[chosen];
    }

    private Direction[] routeOrder() {
        Direction facing = Direction.fromYRot(ServerAim.yaw(mc.player.getYRot()));
        return new Direction[] {
            facing,
            facing.getClockWise(),
            facing.getCounterClockWise(),
            facing.getOpposite()
        };
    }

    private boolean stillAhead(BlockPos feet) {
        return AscentStepPolicy.stillAhead(step.getX() - feet.getX(),
            step.getY() - feet.getY(), step.getZ() - feet.getZ());
    }

    private Carve probeAt(BlockPos feet, BlockPos stepCell) {
        boolean stepSolid = !MovementHelper.canWalkThrough(mc.level, stepCell);
        AscentStepPolicy.Cell low = classify(stepCell.above(1));
        AscentStepPolicy.Cell high = classify(stepCell.above(2));
        AscentStepPolicy.Cell head = classify(feet.above(2));
        if (!AscentStepPolicy.carvable(stepSolid, low, high, head)) return null;
        return new Carve(stepCell, stepCell.above(1), stepCell.above(2), feet.above(2),
            AscentStepPolicy.remaining(low, high, head), false);
    }

    private boolean ladderViable(BlockPos cell) {
        if (mc.level == null) return false;
        if (!cfg.allowLadders.get()) return false;
        if (!mc.level.getBlockState(cell).is(BlockTags.CLIMBABLE)) return false;
        return LadderRoutePolicy.viable(true, ladderRise(cell),
            MovementHelper.isSafeToStandAt(mc.level, cell.above(ladderRise(cell))));
    }

    private int ladderRise(BlockPos cell) {
        int rise = 0;
        BlockPos p = cell;
        while (rise < LADDER_MAX_RISE && mc.level.getBlockState(p).is(BlockTags.CLIMBABLE)) {
            rise++;
            p = p.above();
        }
        return rise;
    }

    private AscentStepPolicy.Cell classify(BlockPos p) {
        if (MovementHelper.canWalkThrough(mc.level, p)) return AscentStepPolicy.Cell.CLEAR;
        return scanner.wantedAt(p) ? AscentStepPolicy.Cell.WANTED : AscentStepPolicy.Cell.BLOCKED;
    }

    private void measureMass() {
        if (massValid) return;
        massValid = true;
        massUpTick = massHereTick = massDownTick = 0;
        if (mc.player == null || scanner.isEmpty()) {
            publishMass();
            return;
        }

        BlockPos feet = mc.player.blockPosition();
        double range = cfg.range.get();
        double radiusSq = range * range;

        for (BlockPos pos : scanner.blocks) {
            int dx = pos.getX() - feet.getX();
            int dz = pos.getZ() - feet.getZ();
            if (dx * dx + dz * dz > radiusSq) continue;
            int dy = pos.getY() - feet.getY();
            if (dy >= 2 && dy < 2 + BAND_LAYERS) massUpTick++;
            else if (dy >= 0 && dy < BAND_LAYERS) massHereTick++;
            else if (dy <= -1 && dy > -1 - BAND_LAYERS) massDownTick++;
        }

        publishMass();
    }

    private void publishMass() {
        diag.ascMassUp = massUpTick;
        diag.ascMassHere = massHereTick;
        diag.ascMassDown = massDownTick;
    }

    public void hopWrittenOff() {
        abandon();
    }

    private void abandon() {
        if (step != null) {
            cooldowns.put(step.asLong(), CARVE_COOLDOWN_TICKS);
            diag.ascAbandons++;
        }
        clearCarve();
    }

    private void dropCarve() {
        clearCarve();
    }

    private void clearCarve() {
        step = null;
        commitTicks = 0;
    }

    private void ageCooldowns() {
        if (cooldowns.isEmpty()) return;
        Iterator<Map.Entry<Long, Integer>> it = cooldowns.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, Integer> e = it.next();
            int left = e.getValue() - 1;
            if (left <= 0) it.remove();
            else e.setValue(left);
        }
    }

    private String word() {
        return AscentStepPolicy.stateWord(carveTick != null,
            carveTick == null ? 0 : carveTick.remaining(), armedTick, reasonTick);
    }
}
