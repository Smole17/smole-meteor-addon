package ru.smole.addon.feature;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.BlockListSetting;
import meteordevelopment.meteorclient.settings.BlockPosSetting;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.ColorSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.ShapeContext;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.BlockView;
import net.minecraft.world.RaycastContext;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.feature.superminer.AimReferencePolicy;
import ru.smole.addon.feature.superminer.BlockEval;
import ru.smole.addon.feature.superminer.BreakAction;
import ru.smole.addon.feature.superminer.BreakCadenceController;
import ru.smole.addon.feature.superminer.BreakTier;
import ru.smole.addon.feature.superminer.BreakTiming;
import ru.smole.addon.feature.superminer.DigDownPolicy;
import ru.smole.addon.feature.superminer.DirectRepositionPolicy;
import ru.smole.addon.feature.superminer.ListMode;
import ru.smole.addon.feature.superminer.MineMode;
import ru.smole.addon.feature.superminer.MineVsWalkPolicy;
import ru.smole.addon.feature.superminer.EaseRotation;
import ru.smole.addon.feature.superminer.EvalInvalidation;
import ru.smole.addon.feature.superminer.FaceScatter;
import ru.smole.addon.feature.superminer.RotationController;
import ru.smole.addon.feature.superminer.SweepAimController;
import ru.smole.addon.feature.superminer.WalkStarvationPolicy;
import ru.smole.addon.feature.superminer.WalkTargetExclusions;
import ru.smole.addon.mixin.IKeyBindingAccessor;
import ru.smole.addon.pathfinder.AStarPathfinder;
import ru.smole.addon.pathfinder.BlockStateAccessor;
import ru.smole.addon.pathfinder.ChunkSnapshot;
import ru.smole.addon.pathfinder.PathExecutor;
import ru.smole.addon.pathfinder.PathfindingService;
import ru.smole.addon.pathfinder.PathReuse;
import ru.smole.addon.pathfinder.WalkMath;
import ru.smole.addon.pathfinder.WorldPathAccess;

public class SuperMiner extends Module {

    // =========================================================================
    // State Machine
    // =========================================================================

    private enum MinerState {
        IDLE,       // No blocks to mine
        MINING,     // Actively breaking a target block
        WALKING,    // Moving to a block via pathfinder or simple movement
        RETURNING   // Walking back to mining area
    }

    // =========================================================================
    // Constants
    // =========================================================================

    private static final int SCAN_INTERVAL = 10;
    // Sweep target budget = expected break ticks + this margin (MightyMiner uses 40)
    private static final int SWEEP_FAILSAFE_TICKS = 40;
    /** Ticks a single tap "settles" before it may re-tap — matches vanilla's post-break cooldown. */
    private static final int TAP_SETTLE_TICKS = 5;
    private static final int EMPTY_CANDIDATE_GRACE = 3;
    private static final int STUCK_THRESHOLD = 40;
    private static final int MAX_PATH_FAILURES = 3;
    private static final int LAYER_STUCK_THRESHOLD = 60;
    private static final int WALK_EXCLUSION_TTL = 600; // 30s: retry failed walk targets later
    private static final int WALK_EXCLUSION_CLEAR_COOLDOWN = 100; // 5s: rate-limit the starvation safety-clear
    private static final int WALK_TARGET_CACHE_TICKS = 40; // 2s: cluster scoring is O(n * 125)
    private static final int LOCAL_MASS_MIN = 4; // reachable at-or-above blocks that justify sweeping in place
    // Past this squared horizontal displacement a WALKING excursion was a real
    // reposition, so the committed mining heading is stale and target selection
    // re-syncs to the live head. (1.5 blocks)^2. See AimReferencePolicy.
    private static final double AIM_REF_REPOSITION_DISTSQ = 2.25;
    // When the area is exhausted, rescan the range*3 cube at most this often
    // instead of every tick.
    private static final int EMPTY_SCAN_INTERVAL = 5;

    // Direct-reposition fast-path: when the stand spot is a flat step / single
    // block up-down and within this horizontal gate, walk straight there this
    // tick instead of the off-thread stand-spot search + A*. See
    // tryDirectReposition / DirectRepositionPolicy.
    private static final double DIRECT_REPOSITION_MAX = 3.0;
    private static final double DIRECT_REPOSITION_MAX_SQ =
        DIRECT_REPOSITION_MAX * DIRECT_REPOSITION_MAX;

    // =========================================================================
    // Settings
    // =========================================================================

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgHumanize = settings.createGroup("Humanize");
    private final SettingGroup sgArea = settings.createGroup("Mining Area");
    private final SettingGroup sgRotation = settings.createGroup("Rotation");
    private final SettingGroup sgPathfinder = settings.createGroup("Pathfinder");
    private final SettingGroup sgFilter = settings.createGroup("Block Filter");
    private final SettingGroup sgRender = settings.createGroup("Render");

    // --- General ---

    private final Setting<MineMode> mineMode = sgGeneral.add(new EnumSetting.Builder<MineMode>()
        .name("mine-mode")
        .description("Adaptive = tap instant blocks, hold slow ones (human-like). Hold/Click = manual override.")
        .defaultValue(MineMode.Adaptive)
        .build()
    );

    private final Setting<Boolean> humanize = sgHumanize.add(new BoolSetting.Builder()
        .name("humanize")
        .description("Add human input cadence (reaction delay, inter-block pauses). Adaptive mode only.")
        .defaultValue(true)
        .visible(() -> mineMode.get() == MineMode.Adaptive)
        .build()
    );

    private final Setting<Integer> reactionDelay = sgHumanize.add(new IntSetting.Builder()
        .name("reaction-delay")
        .description("Max ticks of reaction delay before the first swing on a new block (randomized 0..N).")
        .defaultValue(3)
        .min(0).max(10).sliderRange(0, 10)
        .visible(() -> mineMode.get() == MineMode.Adaptive && humanize.get())
        .build()
    );

    private final Setting<Integer> interBlockPause = sgHumanize.add(new IntSetting.Builder()
        .name("inter-block-pause")
        .description("Max ticks of pause after a block breaks before the next (randomized 0..N).")
        .defaultValue(4)
        .min(0).max(20).sliderRange(0, 20)
        .visible(() -> mineMode.get() == MineMode.Adaptive && humanize.get())
        .build()
    );

    private final Setting<Integer> maxAirborneWait = sgHumanize.add(new IntSetting.Builder()
        .name("max-airborne-wait")
        .description("Max ticks to wait to land before mining a penalized block in the air (0 = mine in air at once).")
        .defaultValue(12)
        .min(0).max(60).sliderRange(0, 60)
        .visible(() -> mineMode.get() == MineMode.Adaptive)
        .build()
    );

    private final Setting<Double> range = sgGeneral.add(new DoubleSetting.Builder()
        .name("range")
        .description("Maximum range to mine blocks.")
        .defaultValue(4.5)
        .min(1).max(6).sliderRange(1, 6)
        .build()
    );

    private final Setting<Boolean> onlyPickaxe = sgGeneral.add(new BoolSetting.Builder()
        .name("only-pickaxe")
        .description("Only mine when holding a pickaxe.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> holdReset = sgGeneral.add(new BoolSetting.Builder()
        .name("hold-reset")
        .description("Periodically release and re-press attack key to prevent stuck mining.")
        .defaultValue(false)
        .visible(() -> mineMode.get() == MineMode.Hold)
        .build()
    );

    private final Setting<Double> holdResetInterval = sgGeneral.add(new DoubleSetting.Builder()
        .name("hold-reset-interval")
        .description("Interval in seconds between hold resets.")
        .defaultValue(2.0)
        .min(0.5).max(10.0).sliderRange(0.5, 10.0)
        .visible(() -> mineMode.get() == MineMode.Hold && holdReset.get())
        .build()
    );

    // --- Mining Area ---

    private final Setting<Boolean> useArea = sgArea.add(new BoolSetting.Builder()
            .name("use-area")
            .description("Only mine blocks within the defined area.")
            .defaultValue(true)
            .build()
    );

    private final Setting<BlockPos> pos1 = sgArea.add(new BlockPosSetting.Builder()
        .name("pos-1")
        .description("First corner of the mining area.")
        .defaultValue(BlockPos.ORIGIN)
        .visible(useArea::get)
        .build()
    );

    private final Setting<BlockPos> pos2 = sgArea.add(new BlockPosSetting.Builder()
        .name("pos-2")
        .description("Second corner of the mining area.")
        .defaultValue(BlockPos.ORIGIN)
        .visible(useArea::get)
        .build()
    );


    private final Setting<Boolean> layerMining = sgArea.add(new BoolSetting.Builder()
        .name("layer-mining")
        .description("Mine area in layers from top to bottom.")
        .defaultValue(false)
        .visible(useArea::get)
        .build()
    );

    private final Setting<Integer> layerHeight = sgArea.add(new IntSetting.Builder()
        .name("layer-height")
        .description("Number of Y levels per layer.")
        .defaultValue(2)
        .min(1).max(5).sliderRange(1, 5)
        .visible(() -> useArea.get() && layerMining.get())
        .build()
    );

    private final Setting<Boolean> topToBottom = sgArea.add(new BoolSetting.Builder()
        .name("top-to-bottom")
        .description("Mine from top to bottom (ON) or bottom to top (OFF).")
        .defaultValue(true)
        .visible(() -> useArea.get() && layerMining.get())
        .build()
    );

    // --- Rotation ---

    private final Setting<Boolean> rotate = sgRotation.add(new BoolSetting.Builder()
        .name("rotate")
        .description("Rotate towards blocks while mining. Walking always rotates toward the path.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> rotationSpeed = sgRotation.add(new DoubleSetting.Builder()
        .name("rotation-speed")
        .description("Walking/returning turn speed (degrees per tick). Mining now uses the time-based transition below.")
        .defaultValue(25.0)
        .min(1).max(180).sliderRange(1, 180)
        .build()
    );

    private final Setting<Integer> transitionTime = sgRotation.add(new IntSetting.Builder()
        .name("transition-time")
        .description("Base milliseconds to ease the head to the next block (scaled by turn distance).")
        .defaultValue(150)
        .min(1).max(1000).sliderRange(1, 1000)
        .visible(rotate::get)
        .build()
    );

    private final Setting<Integer> transitionTimeRandom = sgRotation.add(new IntSetting.Builder()
        .name("transition-time-random")
        .description("Extra random milliseconds added to the transition time, per block (0..N).")
        .defaultValue(120)
        .min(0).max(1000).sliderRange(0, 1000)
        .visible(rotate::get)
        .build()
    );

    private final Setting<Double> maxTurnSpeed = sgRotation.add(new DoubleSetting.Builder()
        .name("max-turn-speed")
        .description("Cap head-turn speed (degrees/second) for both mining AND walking/returning turns. Large or opposite turns are stretched to stay under it and start gently, so leaving a block to go to another target eases instead of snapping. 0 = no limit (old snap).")
        .defaultValue(320.0)
        .min(0).max(1000).sliderRange(60, 600)
        .visible(rotate::get)
        .build()
    );

    private final Setting<Double> curveAmount = sgRotation.add(new DoubleSetting.Builder()
        .name("curve-amount")
        .description("How much the head arcs into the block (Bezier bow); 0 = straight line.")
        .defaultValue(1.0)
        .min(0).max(5).sliderRange(0, 5)
        .visible(rotate::get)
        .build()
    );

    private final Setting<Boolean> settleDrift = sgRotation.add(new BoolSetting.Builder()
        .name("settle-drift")
        .description("Sometimes add a second small drift to a farther point on the block, like a human settling the aim.")
        .defaultValue(true)
        .visible(rotate::get)
        .build()
    );

    private final Setting<Boolean> restoreRotation = sgRotation.add(new BoolSetting.Builder()
        .name("restore-rotation")
        .description("Restore player rotation to last mining position when deactivating.")
        .defaultValue(true)
        .visible(rotate::get)
        .build()
    );

    private final Setting<Double> minPitch = sgRotation.add(new DoubleSetting.Builder()
        .name("min-pitch")
        .description("Minimum pitch (looking up). Negative = looking up. -90 = straight up.")
        .defaultValue(-60.0)
        .min(-90).max(0).sliderRange(-90, 0)
        .visible(rotate::get)
        .build()
    );

    private final Setting<Double> maxPitch = sgRotation.add(new DoubleSetting.Builder()
        .name("max-pitch")
        .description("Maximum pitch (looking down). Positive = looking down. 90 = straight down.")
        .defaultValue(85.0)
        .min(0).max(90).sliderRange(0, 90)
        .visible(rotate::get)
        .build()
    );

    // --- Pathfinder ---

    private final Setting<Boolean> usePathfinder = sgPathfinder.add(new BoolSetting.Builder()
        .name("use-pathfinder")
        .description("Use pathfinder to walk to mining area.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> autoWalk = sgPathfinder.add(new BoolSetting.Builder()
        .name("auto-walk")
        .description("Automatically walk along the path.")
        .defaultValue(true)
        .visible(usePathfinder::get)
        .build()
    );

    private final Setting<Boolean> allowSprint = sgPathfinder.add(new BoolSetting.Builder()
        .name("allow-sprint")
        .description("Allow sprinting when walking to target.")
        .defaultValue(true)
        .visible(() -> usePathfinder.get() && autoWalk.get())
        .build()
    );

    private final Setting<Boolean> allowJump = sgPathfinder.add(new BoolSetting.Builder()
        .name("allow-jump")
        .description("Allow jumping when walking to target.")
        .defaultValue(true)
        .visible(() -> usePathfinder.get() && autoWalk.get())
        .build()
    );

    private final Setting<Boolean> useSneak = sgPathfinder.add(new BoolSetting.Builder()
        .name("use-sneak")
        .description("Hold sneak while mining (releases when jumping).")
        .defaultValue(false)
        .visible(usePathfinder::get)
        .build()
    );

    private final Setting<Integer> pathfindMaxIterations = sgPathfinder.add(new IntSetting.Builder()
        .name("max-iterations")
        .description("Maximum pathfinding iterations (higher = slower but more thorough).")
        .defaultValue(5000)
        .min(500).max(50000).sliderRange(500, 20000)
        .visible(usePathfinder::get)
        .build()
    );

    private final Setting<Integer> maxFallHeight = sgPathfinder.add(new IntSetting.Builder()
        .name("max-fall-height")
        .description("Maximum blocks to fall during pathfinding.")
        .defaultValue(3)
        .min(1).max(10).sliderRange(1, 10)
        .visible(usePathfinder::get)
        .build()
    );

    private final Setting<Boolean> smoothPath = sgPathfinder.add(new BoolSetting.Builder()
        .name("smooth-path")
        .description("Smooth the calculated path for more natural movement.")
        .defaultValue(true)
        .visible(usePathfinder::get)
        .build()
    );

    private final Setting<Boolean> returnToArea = sgPathfinder.add(new BoolSetting.Builder()
        .name("return-to-area")
        .description("Automatically return to mining area if player leaves it.")
        .defaultValue(true)
        .visible(useArea::get)
        .build()
    );

    private final Setting<Boolean> pauseMiningWhileMoving = sgPathfinder.add(new BoolSetting.Builder()
        .name("pause-mining-while-moving")
        .description("Don't mine while actively walking. Helps avoid anticheat detection.")
        .defaultValue(false)
        .visible(usePathfinder::get)
        .build()
    );

    private final Setting<Integer> maxReturnDistance = sgPathfinder.add(new IntSetting.Builder()
        .name("max-return-distance")
        .description("Maximum distance from area to attempt returning (blocks).")
        .defaultValue(32)
        .min(5).max(100).sliderRange(5, 100)
        .visible(() -> useArea.get() && returnToArea.get())
        .build()
    );

    private final Setting<Double> miningDistance = sgPathfinder.add(new DoubleSetting.Builder()
        .name("mining-distance")
        .description("Target distance to blocks when pathfinding (closer = more thorough mining).")
        .defaultValue(1.0)
        .min(1.0).max(5.0).sliderRange(1.0, 5.0)
        .visible(usePathfinder::get)
        .build()
    );

    private final Setting<Integer> minBlocksToMove = sgPathfinder.add(new IntSetting.Builder()
        .name("min-blocks-to-move")
        .description("Minimum percentage of blocks that must be mined before moving to next area (0-100%).")
        .defaultValue(50)
        .min(0).max(100).sliderRange(0, 100)
        .visible(usePathfinder::get)
        .build()
    );

    private final Setting<Boolean> renderPath = sgPathfinder.add(new BoolSetting.Builder()
        .name("render-path")
        .description("Render the calculated path.")
        .defaultValue(true)
        .visible(usePathfinder::get)
        .build()
    );

    private final Setting<SettingColor> pathColor = sgPathfinder.add(new ColorSetting.Builder()
        .name("path-color")
        .description("Color of the path render.")
        .defaultValue(new SettingColor(0, 150, 255, 200))
        .visible(() -> usePathfinder.get() && renderPath.get())
        .build()
    );

    // --- Block Filter ---

    private final Setting<ListMode> listMode = sgFilter.add(new EnumSetting.Builder<ListMode>()
        .name("list-mode")
        .description("Selection mode for block filter.")
        .defaultValue(ListMode.Blacklist)
        .build()
    );

    private final Setting<List<Block>> blacklist = sgFilter.add(new BlockListSetting.Builder()
        .name("blacklist")
        .description("Blocks that will NOT be mined.")
        .visible(() -> listMode.get() == ListMode.Blacklist)
        .build()
    );

    private final Setting<List<Block>> whitelist = sgFilter.add(new BlockListSetting.Builder()
        .name("whitelist")
        .description("Only these blocks will be mined.")
        .visible(() -> listMode.get() == ListMode.Whitelist)
        .build()
    );

    // --- Render ---

    private final Setting<Boolean> render = sgRender.add(new BoolSetting.Builder()
        .name("render")
        .description("Render the block being mined and area.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> renderBlocksToMine = sgRender.add(new BoolSetting.Builder()
        .name("render-blocks-to-mine")
        .description("Render all blocks in the mining list.")
        .defaultValue(false)
        .visible(render::get)
        .build()
    );

    private final Setting<Boolean> renderCurrentTarget = sgRender.add(new BoolSetting.Builder()
        .name("render-current-target")
        .description("Render the block currently being mined.")
        .defaultValue(true)
        .visible(render::get)
        .build()
    );

    private final Setting<Boolean> renderNextTarget = sgRender.add(new BoolSetting.Builder()
        .name("render-next-target")
        .description("Render the next block to walk to when no reachable blocks nearby.")
        .defaultValue(true)
        .visible(render::get)
        .build()
    );

    private final Setting<Boolean> renderArea = sgRender.add(new BoolSetting.Builder()
        .name("render-area")
        .description("Render the mining area.")
        .defaultValue(true)
        .visible(() -> render.get() && useArea.get())
        .build()
    );

    private final Setting<ShapeMode> shapeMode = sgRender.add(new EnumSetting.Builder<ShapeMode>()
        .name("shape-mode")
        .description("How the shapes are rendered.")
        .defaultValue(ShapeMode.Both)
        .visible(render::get)
        .build()
    );

    private final Setting<SettingColor> sideColor = sgRender.add(new ColorSetting.Builder()
        .name("side-color")
        .description("The side color.")
        .defaultValue(new SettingColor(0, 255, 0, 50))
        .visible(render::get)
        .build()
    );

    private final Setting<SettingColor> lineColor = sgRender.add(new ColorSetting.Builder()
        .name("line-color")
        .description("The line color.")
        .defaultValue(new SettingColor(0, 255, 0, 255))
        .visible(render::get)
        .build()
    );

    private final Setting<SettingColor> areaSideColor = sgRender.add(new ColorSetting.Builder()
        .name("area-side-color")
        .description("The area side color.")
        .defaultValue(new SettingColor(255, 255, 0, 20))
        .visible(() -> render.get() && renderArea.get())
        .build()
    );

    private final Setting<SettingColor> areaLineColor = sgRender.add(new ColorSetting.Builder()
        .name("area-line-color")
        .description("The area line color.")
        .defaultValue(new SettingColor(255, 255, 0, 100))
        .visible(() -> render.get() && renderArea.get())
        .build()
    );

    private final Setting<SettingColor> currentTargetSideColor = sgRender.add(new ColorSetting.Builder()
        .name("current-target-side-color")
        .description("Side color of the block being mined.")
        .defaultValue(new SettingColor(255, 0, 0, 80))
        .visible(() -> render.get() && renderCurrentTarget.get())
        .build()
    );

    private final Setting<SettingColor> currentTargetLineColor = sgRender.add(new ColorSetting.Builder()
        .name("current-target-line-color")
        .description("Line color of the block being mined.")
        .defaultValue(new SettingColor(255, 0, 0, 255))
        .visible(() -> render.get() && renderCurrentTarget.get())
        .build()
    );

    private final Setting<SettingColor> nextTargetSideColor = sgRender.add(new ColorSetting.Builder()
        .name("next-target-side-color")
        .description("Side color of the next block to walk to.")
        .defaultValue(new SettingColor(0, 150, 255, 60))
        .visible(() -> render.get() && renderNextTarget.get())
        .build()
    );

    private final Setting<SettingColor> nextTargetLineColor = sgRender.add(new ColorSetting.Builder()
        .name("next-target-line-color")
        .description("Line color of the next block to walk to.")
        .defaultValue(new SettingColor(0, 150, 255, 255))
        .visible(() -> render.get() && renderNextTarget.get())
        .build()
    );

    // =========================================================================
    // Runtime State
    // =========================================================================

    private MinerState state = MinerState.IDLE;
    private final List<BlockPos> blocksToMine = new ArrayList<>();
    private final Set<BlockPos> blocksToMineSet = new HashSet<>();
    private int scanTicks = 0;

    // Cross-tick memo of player-eye reachability / aim points: findBestReachableBlock,
    // hasLocalMass, collectAimCandidates and findNextTarget all raycast the same
    // blocks, and these results only change when the eye moves, the mined block
    // breaks, or a periodic rescan runs — so entries persist across ticks and are
    // invalidated selectively (see the onTick invalidation triggers below and
    // invalidateAround). AIM_MISS marks a block proven unreachable (vs. absent ==
    // not yet computed).
    private final Map<Long, Vec3d> aimPointMemo = new HashMap<>();
    private static final Vec3d AIM_MISS = new Vec3d(Double.NaN, Double.NaN, Double.NaN);

    // Cross-tick memo of the eye-independent per-block facts (state, hardness,
    // break delta/ticks, accessibility) that collectAimCandidates,
    // findBestReachableBlock, hasLocalMass and findNextTarget each recompute
    // for the same block. Persists across ticks; invalidated selectively (held
    // tool change, the watched block breaking, or a periodic rescan).
    private final Map<Long, BlockEval> evalMemo = new HashMap<>();

    // Selective invalidation state for aimPointMemo/evalMemo (see onTick and
    // invalidateAround): the eye position and held item as of the last cache
    // refresh, and the block currently being watched for a completed break.
    private Vec3d lastEvalEyePos;
    private net.minecraft.item.Item lastHeldItem;
    private BlockPos evalBreakWatch;
    private static final double EVAL_EYE_EPS = 0.25;

    // Per-tick memo of the walk target: findWalkTarget is queried 2-3x per tick,
    // so compute it once and advance its 40-tick staleness age once per tick.
    private BlockPos walkTargetTick = null;
    private boolean walkTargetTickValid = false;

    // Target
    private BlockPos targetBlock = null;
    private BlockPos nextTarget = null;

    // Rotation
    private float serverYaw, serverPitch; // the applied rotation (frame-written)
    private float lastMiningYaw, lastMiningPitch;

    // Render-frame rotation driver: the tick decides the target + schedules the
    // motion; onRender samples it by wall-clock time and applies it to the
    // player, so aiming is smooth at the frame rate, not quantized to 20 Hz.
    private RotationController rot;          // walking/returning FOLLOW turn
    private EaseRotation miningRot;          // mining eased block-to-block transition
    private final java.util.Random rotRandom = new java.util.Random();
    private boolean driveRotation = false;   // may the frame handler move the head?
    private boolean crosshairOnTarget = true;// gates the break until the ease arrives
    private float rotTargetYaw, rotTargetPitch;
    // Last sweep target seen in tickMining; a change means a genuine block->block
    // switch, which is when the head-turn ramp fires.
    private long prevSweepTargetId = SweepAimController.NO_TARGET;
    // Committed mining heading: the reference the sweep SELECTS against, frozen
    // across brief WALKING excursions so a reposition turn does not yank the aim
    // to a block behind the player (the "digs a block behind, then turns back"
    // oscillation). Re-synced to the live head once the player has genuinely
    // repositioned past AIM_REF_REPOSITION_DISTSQ (see AimReferencePolicy).
    private float aimRefYaw, aimRefPitch;
    private boolean aimRefValid = false;
    private double aimRefX, aimRefZ;
    private float clampMaxPitch = 90f;       // per-target endpoint pitch clamp (dig-down exempt)
    private static final float WALK_TURN_MULTIPLIER = 1.5f;  // face the path a bit faster than mining
    private static final float MINE_TURN_MULTIPLIER = 2.0f;  // sweep between blocks faster than a plain walk turn

    // Sweep mining
    private SweepAimController sweep;
    private int emptyCandidateTicks = 0;

    // Mining action
    private boolean attackKeyPressed = false;
    private int holdResetTimer = 0;
    private boolean isInResetPause = false;
    private int resetPauseTicks = 0;

    // Adaptive break cadence
    private final BreakCadenceController cadence = new BreakCadenceController(new Random());
    private int tapCooldown = 0;
    private long breakTargetId = BreakCadenceController.NO_TARGET;
    private Block breakTargetType = null;

    // Pathfinding / movement
    private AStarPathfinder pathfinder;
    private PathExecutor pathExecutor;
    // Off-thread route computation: the stand-spot search + A* run on a worker,
    // the result is applied back on the client thread guarded by a generation
    // counter. Created in onActivate, shut down in onDeactivate.
    private PathfindingService pathService;
    private int pathFailures = 0;
    private int pathCooldown = 0;
    // The walk target the most recently SUBMITTED off-thread search was issued
    // for (in flight or done), set in calculatePath. The per-tick recompute/
    // cancel decision keys on this, NOT on the last *successful* target: keying
    // on success re-issued and cancelled the in-flight search every tick until
    // it succeeded, so any search longer than one tick (cold-JVM first
    // activation, or a long route) never survived to feed the executor. See
    // PathReuse#targetChanged.
    private BlockPos lastRequestedTarget = null;
    // Set by onTick's break-detection guard (c) when a broken block sits within
    // 1 block of a remaining path waypoint; consumed (and cleared) by the next
    // handlePathfinding recompute decision so a wall opening near the route
    // forces a fresh search instead of waiting out pathCooldown on a stale path.
    private boolean brokeNearPath = false;
    private int initialBlocksInRange = 0;
    private int walkingStuckTicks = 0;
    private BlockPos progressDest = null;
    private double bestProgressDist = Double.MAX_VALUE;
    private static final int WALKING_STUCK_THRESHOLD = 60; // 3 seconds

    // Walk-target exclusions + cached stand spot for the current walk target
    private WalkTargetExclusions walkExclusions = new WalkTargetExclusions(WALK_EXCLUSION_TTL);
    private int walkExclusionClearCooldown = 0;
    private BlockPos standSpotTarget = null;
    private BlockPos standSpotCache = null;
    private BlockPos walkTargetCached = null;
    private int walkTargetCacheAge = 0;

    // Layer mining
    private int currentLayerIndex = 0;
    private int layerStuckCounter = 0;
    private int layerRestartCooldown = 0;

    // Return to area
    private BlockPos returnTarget = null;

    // =========================================================================
    // Constructor
    // =========================================================================

    public SuperMiner() {
        super(SmoleAddon.CATEGORY, "super-miner", "Mines blocks with realistic head movement pattern like a real player.");
    }

    // =========================================================================
    // Info String
    // =========================================================================

    @Override
    public String getInfoString() {
        String stateTag = switch (state) {
            case IDLE -> "Idle";
            case MINING -> "Mining";
            case WALKING -> "Walk";
            case RETURNING -> "Return";
        };
        if (useArea.get() && layerMining.get()) {
            int totalLayers = getTotalLayers();
            return stateTag + " L" + (currentLayerIndex + 1) + "/" + totalLayers + " [" + blocksToMine.size() + "]";
        }
        return stateTag + " [" + blocksToMine.size() + "]";
    }

    // =========================================================================
    // Lifecycle
    // =========================================================================

    @Override
    public void onActivate() {
        state = MinerState.IDLE;
        blocksToMine.clear();
        blocksToMineSet.clear();
        scanTicks = SCAN_INTERVAL; // scan on the first tick, then throttle

        targetBlock = null;
        nextTarget = null;

        attackKeyPressed = false;
        holdResetTimer = 0;
        isInResetPause = false;
        resetPauseTicks = 0;

        pathfinder = new AStarPathfinder(
            pathfindMaxIterations.get(),
            maxFallHeight.get(),
            true,
            allowJump.get()
        );
        pathExecutor = new PathExecutor();
        pathExecutor.setAllowSprint(allowSprint.get());
        pathExecutor.setAllowJump(allowJump.get());
        pathService = new PathfindingService();
        pathFailures = 0;
        pathCooldown = 0;
        lastRequestedTarget = null;
        initialBlocksInRange = 0;

        sweep = new SweepAimController(SWEEP_FAILSAFE_TICKS, 100, new Random());
        rot = new RotationController();
        miningRot = new EaseRotation();
        driveRotation = false;
        emptyCandidateTicks = 0;
        prevSweepTargetId = SweepAimController.NO_TARGET;
        aimRefValid = false;

        walkExclusions = new WalkTargetExclusions(WALK_EXCLUSION_TTL);
        walkExclusionClearCooldown = 0;
        standSpotTarget = null;
        standSpotCache = null;
        walkTargetCached = null;
        walkTargetCacheAge = 0;

        // Start on the nearest layer that still has blocks: starting at the
        // top while standing at the bottom of a shaft points every walk
        // target at unreachable ceiling blocks, and starting on the already
        // spent layer underfoot never mines anything.
        currentLayerIndex = closestLayerToPlayer();
        layerStuckCounter = 0;
        layerRestartCooldown = 0;
        returnTarget = null;

        if (mc.player != null) {
            serverYaw = mc.player.getYaw();
            serverPitch = mc.player.getPitch();
            lastMiningYaw = serverYaw;
            lastMiningPitch = serverPitch;
            rot.sync(serverYaw, serverPitch);
        }
    }

    @Override
    public void onDeactivate() {
        exitState(state);
        blocksToMine.clear();
        blocksToMineSet.clear();
        targetBlock = null;
        nextTarget = null;

        if (restoreRotation.get() && rotate.get() && mc.player != null) {
            mc.player.setYaw(lastMiningYaw);
            mc.player.setPitch(lastMiningPitch);
        }

        if (pathfinder != null) pathfinder.stop();
        // Cancel any in-flight off-thread search and stop accepting its result:
        // shutdown() bumps nothing but sets the stop flag and kills the worker;
        // nulling pathService makes applyPathResult drop a late mc.execute callback.
        if (pathService != null) {
            pathService.requestStop();
            pathService.shutdown();
            pathService = null;
        }
        if (pathExecutor != null) {
            pathExecutor.stop();
            pathExecutor.releaseAllKeys();
        }

        releaseAllKeys();
    }

    // =========================================================================
    // State Machine
    // =========================================================================

    private void setState(MinerState newState) {
        if (state == newState) return;
        exitState(state);
        state = newState;
        enterState(newState);
    }

    private void exitState(MinerState s) {
        switch (s) {
            case MINING -> {
                setAttackKeyPressed(false);
                attackKeyPressed = false;
                holdResetTimer = 0;
                isInResetPause = false;
                resetPauseTicks = 0;
                cadence.reset();
                tapCooldown = 0;
                breakTargetId = BreakCadenceController.NO_TARGET;
                breakTargetType = null;
                if (sweep != null) sweep.reset();
                if (miningRot != null) miningRot.clear();
                targetBlock = null;
            }
            case WALKING, RETURNING -> {
                if (pathExecutor != null) {
                    pathExecutor.stop();
                    pathExecutor.releaseAllKeys();
                }
                // Leaving a walking state: any in-flight route search is now for a
                // spot we no longer care about — cancel it so the worker bails.
                if (pathService != null) {
                    pathService.bumpGeneration();
                    pathService.requestStop();
                }
                // The cancelled search is abandoned; forget the target it was for
                // so re-entering WALKING issues a fresh one rather than treating
                // the stale request as still in flight.
                lastRequestedTarget = null;
                releaseAllKeys();
                pathCooldown = 0;
                if (s == MinerState.RETURNING) returnTarget = null;
            }
            default -> {}
        }
    }

    private void enterState(MinerState s) {
        switch (s) {
            case MINING -> {
                emptyCandidateTicks = 0;
                cadence.reset();
                tapCooldown = 0;
                breakTargetId = BreakCadenceController.NO_TARGET;
                breakTargetType = null;
                if (mc.player != null) {
                    serverYaw = mc.player.getYaw();
                    serverPitch = mc.player.getPitch();
                    if (rot != null) rot.sync(serverYaw, serverPitch);
                }
                prevSweepTargetId = SweepAimController.NO_TARGET;
                if (miningRot != null) miningRot.clear();
            }
            case WALKING -> {
                pathFailures = 0;
                initialBlocksInRange = 0;
                walkingStuckTicks = 0;
                progressDest = null;
            }
            case RETURNING -> {
                pathFailures = 0;
                returnTarget = null;
                walkingStuckTicks = 0;
                progressDest = null;
            }
            default -> {}
        }
    }

    // =========================================================================
    // Main Tick
    // =========================================================================

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        // Each tick re-decides whether the frame handler may move the head; the
        // states that want rotation set it back to true below. This MUST precede
        // the early-return guards: a tick that short-circuits (no player, creative,
        // pickaxe unequipped) has to release the camera, otherwise the render
        // frame keeps pinning it to the last target from the previous mining tick.
        driveRotation = false;

        if (mc.player == null || mc.world == null) return;
        if (mc.player.getAbilities().creativeMode) return;
        if (onlyPickaxe.get() && !isHoldingPickaxe()) return;

        // aimPointMemo/evalMemo persist across ticks (see field comments above);
        // invalidate them selectively rather than clearing every tick so a stable
        // mining sweep does near-zero raycasts. Every trigger below only ever
        // DROPS cache entries, never serves stale data as fresh, so a missed
        // invalidation is at worst one selection tick stale and self-corrects
        // via the next trigger or the periodic rescan in scanBlocks().

        // (a) player moved enough that reachability/aim points may have shifted
        Vec3d evalEye = mc.player.getEyePos();
        if (EvalInvalidation.eyeMoved(lastEvalEyePos, evalEye, EVAL_EYE_EPS)) {
            evalMemo.clear();
            aimPointMemo.clear();
            lastEvalEyePos = evalEye;
        }
        // (b) held tool changed -> break progress per tool changed
        net.minecraft.item.Item held = mc.player.getMainHandStack().getItem();
        if (held != lastHeldItem) { evalMemo.clear(); lastHeldItem = held; }
        // (c) the block we were breaking is now air -> its neighbourhood's occlusion/facts changed
        if (evalBreakWatch != null && mc.world.getBlockState(evalBreakWatch).isAir()) {
            invalidateAround(evalBreakWatch);
            // The break may have opened/changed terrain along the active walk route:
            // if it's within 1 block of any remaining waypoint, force a fresh search
            // on the next handlePathfinding call rather than waiting out pathCooldown
            // on a path that may now be stale or suboptimal.
            if (pathExecutor != null && pathExecutor.isActive()) {
                List<BlockPos> rem = pathExecutor.getRemainingPath();
                if (rem != null) {
                    for (BlockPos wp : rem) {
                        if (Math.abs(wp.getX() - evalBreakWatch.getX()) <= 1
                                && Math.abs(wp.getY() - evalBreakWatch.getY()) <= 1
                                && Math.abs(wp.getZ() - evalBreakWatch.getZ()) <= 1) {
                            brokeNearPath = true;
                            break;
                        }
                    }
                }
            }
            evalBreakWatch = null;
        }

        walkTargetTickValid = false;

        // Periodic block scan (throttle the empty-area rescan off every-tick)
        scanTicks++;
        if (scanTicks >= SCAN_INTERVAL || (blocksToMine.isEmpty() && scanTicks >= EMPTY_SCAN_INTERVAL)) {
            scanBlocks();
            scanTicks = 0;
        }

        walkExclusions.tick();
        if (walkExclusionClearCooldown > 0) walkExclusionClearCooldown--;

        // Handle layer progression
        if (useArea.get() && layerMining.get()) {
            handleLayerProgression();
        }

        // Priority check: should we be RETURNING?
        if (shouldReturn()) {
            if (state != MinerState.RETURNING) setState(MinerState.RETURNING);
            tickReturning();
            return;
        }

        // If we were returning but are now back inside, transition out
        if (state == MinerState.RETURNING) {
            setState(MinerState.IDLE);
        }

        // No blocks -> IDLE
        if (blocksToMine.isEmpty()) {
            if (state != MinerState.IDLE) setState(MinerState.IDLE);
            targetBlock = null;
            nextTarget = null;
            return;
        }

        // State tick
        switch (state) {
            case IDLE -> tickIdle();
            case MINING -> tickMining();
            case WALKING -> tickWalking();
            case RETURNING -> tickReturning(); // fallthrough safety
        }

        // Watch the current mining target so the next tick's guard (c) can
        // detect the break and invalidate its neighbourhood. null is fine —
        // guard (c) no-ops on a null watch.
        evalBreakWatch = targetBlock;
    }

    /** Drops both cross-tick memos for every block in the (2r+1)^3 cube around p. */
    private void invalidateAround(BlockPos p) {
        for (long k : EvalInvalidation.neighborhoodKeys(p, 1)) {
            evalMemo.remove(k);
            aimPointMemo.remove(k);
        }
    }

    // =========================================================================
    // State: IDLE
    // =========================================================================

    private void tickIdle() {
        // Mine the reachable clutter in front of us by default. Walk off to a
        // denser mass only when it is close enough to be worth approaching
        // (within the trek gate) or already snug (near/local mass) — a far
        // dense cluster must not strand the player next to mineable blocks it
        // can never reach. See mineBeatsWalk / MineVsWalkPolicy.
        BlockPos reachable = findBestReachableBlock();
        BlockPos walkTarget = findWalkTarget();
        if (mineBeatsWalk(reachable, walkTarget) && hasMineableCandidate()) {
            setState(MinerState.MINING);
            tickMining();
            return;
        }

        // Nothing worth mining here (or nothing reachable) - walk to the mass.
        // If every candidate is excluded as unworkable, stand still instead
        // of flapping states; exclusions expire, so this retries on its own.
        if (walkTarget != null) {
            setState(MinerState.WALKING);
            tickWalking();
        }
    }

    /** The "snug against the mass" distance: close enough that a full-range
     *  sweep from here buries the range sphere in the mass and clears a big
     *  chunk, instead of scraping the nearest face at the edge of reach. */
    private double nearMassGate() {
        return Math.max(2.5, range.get() * 0.6);
    }

    /** Close enough to the walk target that a mining sweep from here covers
     *  its surroundings, not just its nearest face at the edge of range. */
    private boolean isNearMass(BlockPos target) {
        if (mc.player == null) return true;
        double gate = nearMassGate();
        return mc.player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(target)) <= gate * gate;
    }

    /**
     * Whether floor blocks (below the feet) may be mined right now — a far
     * elevated walk target is not a reason to refuse the floor underfoot.
     * @see DigDownPolicy
     */
    private boolean floorMiningAllowed(BlockPos walkTarget) {
        if (mc.player == null) return true;
        double gate = nearMassGate();
        double distSq = walkTarget == null ? 0.0
            : mc.player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(walkTarget));
        return DigDownPolicy.allowed(
            mc.player.getBlockPos().getY(),
            walkTarget != null,
            walkTarget == null ? 0 : walkTarget.getY(),
            distSq,
            gate * gate);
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
        if (mc.player == null || mc.world == null) return false;

        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        // Count only blocks within the snug gate, not the full mining range: a
        // mass clipping the far edge of reach while walking forward must not
        // trip MINING. Doing so mined the leading crescent, walked a hair, and
        // mined the next crescent — the nibbling that wastes an approach. When
        // this fires the player is genuinely on/against the mass, so the
        // full-range sweep that follows clears a big chunk in one pass.
        double gate = nearMassGate();
        double gateSq = gate * gate;
        boolean digDown = floorMiningAllowed(walkTarget);
        int minCountedY = playerPos.getY() - (digDown ? 1 : 0);
        int found = 0;

        for (BlockPos pos : blocksToMine) {
            if (pos.getY() < minCountedY) continue;
            Vec3d blockCenter = Vec3d.ofCenter(pos);
            if (eyePos.squaredDistanceTo(blockCenter) > gateSq) continue;

            BlockEval e = evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0) continue;
            if (!e.accessible) continue;
            if (!reachableFromEye(pos)) continue;

            if (++found >= LOCAL_MASS_MIN) return true;
        }
        return false;
    }

    /**
     * Whether to MINE the reachable block now instead of WALKING to the denser
     * walk-target mass. Applied identically at the IDLE and WALKING decision
     * points. Nearest-first: an at-or-above reachable block always mines here.
     * See {@link MineVsWalkPolicy}.
     */
    private boolean mineBeatsWalk(BlockPos reachable, BlockPos walkTarget) {
        if (reachable == null || mc.player == null) return false;
        if (walkTarget == null) return true;
        boolean upper = reachable.getY() >= mc.player.getBlockPos().getY();
        // Nearest-first: a block reachable at or above the feet is always mined
        // before trekking, so skip the pricey isNearMass/hasLocalMass passes.
        if (upper) return true;
        // Floor-only: defer to the near/local mass (dig-down) decision so a lone
        // floor block does not bore a shaft straight down.
        boolean near = isNearMass(walkTarget);
        boolean local = !near && hasLocalMass(walkTarget); // hasLocalMass is the pricey pass
        return MineVsWalkPolicy.mineInPlace(true, false, true, near, local);
    }

    // =========================================================================
    // State: MINING
    // =========================================================================

    private void tickMining() {
        if (mc.player == null || mc.world == null) return;

        List<SweepAimController.Candidate> candidates = collectAimCandidates();

        if (candidates.isEmpty()) {
            // A 1-tick raycast flicker must not thrash the state machine:
            // each MINING exit releases the attack key and resets vanilla
            // break progress. Hold the state (and LMB) briefly.
            if (++emptyCandidateTicks < EMPTY_CANDIDATE_GRACE) {
                if (mineMode.get() != MineMode.Click) {
                    mineBlockHold(!(pauseMiningWhileMoving.get() && isPlayerMoving()));
                }
                return;
            }
            targetBlock = null;
            if (blocksToMine.isEmpty()) {
                setState(MinerState.IDLE);
            } else {
                setState(MinerState.WALKING);
            }
            return;
        }
        emptyCandidateTicks = 0;

        // Pause-while-moving pauses only the breaking, not the aiming: the head
        // keeps smoothly tracking the target (no hand-back to manual, no snap on
        // resume). LMB still never fires while moving (the anti-cheat intent).
        // The sweep is told not to accrue its "stuck" budget while paused
        // (accrueStuck = !breakPaused) so a block the head rests on during the
        // walk is not burned as unmineable.
        boolean breakPaused = pauseMiningWhileMoving.get() && isPlayerMoving();

        float minP = minPitch.get().floatValue();
        float maxP = maxPitch.get().floatValue();

        if (rotate.get()) {
            // Select against the committed mining heading, not the live head: a
            // brief WALKING turn can have dragged the head toward a walk target
            // behind the mining face, and selecting from there picks a block
            // behind the player (the "digs a block behind, then turns back"
            // oscillation). Keep the committed heading until the player has
            // genuinely repositioned, then adopt the live head. The live head
            // (serverYaw/serverPitch) still drives on-target/dwell and the ease.
            boolean useCommittedRef = aimRefValid && !AimReferencePolicy.repositioned(
                aimRefX, aimRefZ, mc.player.getX(), mc.player.getZ(), AIM_REF_REPOSITION_DISTSQ);
            float selYaw = useCommittedRef ? aimRefYaw : serverYaw;
            float selPitch = useCommittedRef ? aimRefPitch : serverPitch;
            SweepAimController.TargetDecision d =
                sweep.tick(selYaw, selPitch, serverYaw, serverPitch, candidates, !breakPaused);

            // Endpoint pitch clamp follows the target's needed pitch when it
            // legitimately exceeds max-pitch (own-column straight-down digs,
            // which the reachability filter exempts) so the crosshair can land.
            float clampMax = maxP;
            if (d.targetId() != SweepAimController.NO_TARGET && d.pitch() > clampMax) {
                clampMax = Math.min(90f, d.pitch());
            }
            clampMaxPitch = clampMax;
            rotTargetYaw = d.yaw();
            rotTargetPitch = MathHelper.clamp(d.pitch(), minP, clampMax);

            // Block->block switch: schedule a fresh MightyMiner-style eased
            // transition to the new block (timed ease + scattered aim point +
            // optional settle hop). Not on the resting-target drift re-glide
            // (same id) — the ease is already holding on that block.
            long sweepTid = d.targetId();
            if (sweepTid != SweepAimController.NO_TARGET && sweepTid != prevSweepTargetId) {
                scheduleTransition(BlockPos.fromLong(sweepTid));
            }
            prevSweepTargetId = sweepTid;

            // Commit to this target's heading as the selection reference for the
            // following ticks. It stays frozen while WALKING (tickMining is not
            // called there), anchored at the mining spot, so a walk turn cannot
            // yank the next selection behind — until AimReferencePolicy sees a
            // real reposition and the branch above falls back to the live head.
            if (sweepTid != SweepAimController.NO_TARGET) {
                aimRefYaw = rotTargetYaw;
                aimRefPitch = rotTargetPitch;
                aimRefX = mc.player.getX();
                aimRefZ = mc.player.getZ();
                aimRefValid = true;
            }

            driveRotation = true;
            // Gate the break on the block actually under the crosshair, not on the
            // sweep's angular distance to the deterministic aim-point centre. The
            // head eases to a randomized face-scatter point (scheduleTransition),
            // which can sit farther than the sweep dead-zone from that centre, so
            // d.onTarget() can read false while the crosshair visibly rests on the
            // target block — stalling the break. getCrosshairBlock() is the ground
            // truth for which block the next click hits.
            BlockPos crosshairBlock = getCrosshairBlock();
            crosshairOnTarget = crosshairBlock != null
                && sweepTid != SweepAimController.NO_TARGET
                && crosshairBlock.asLong() == sweepTid;

            // Stall rescue: the head is driven by the SCATTERED ease
            // (scheduleTransition), which fires only on a target CHANGE. For a
            // stable target the ease comes to rest on a scatter/edge point whose
            // float-degree-quantized angle makes getCrosshairBlock() graze into
            // air — so the crosshair never lands, the break gate never opens, and
            // with no re-aim the head holds LMB on air indefinitely (the observed
            // mine=40/brk=0/xAir=40 dead stalls). When the ease has SETTLED but
            // the crosshair is not on the target, re-aim straight (no scatter, no
            // bow) at the sweep's own validated aim — rotTargetYaw/Pitch is the
            // yaw/pitch of visibleAimPoint, the reliable central strike point the
            // candidate was accepted on — so the crosshair lands and mining
            // resumes. Only fires when settled+off-target, so the humanized
            // block-to-block ease is untouched.
            if (!crosshairOnTarget && sweepTid != SweepAimController.NO_TARGET
                    && miningRot != null && !miningRot.active()) {
                miningRot.clear();
                miningRot.queue(EaseRotation.buildHop(serverYaw, serverPitch,
                    rotTargetYaw, rotTargetPitch,
                    Math.max(1L, transitionTime.get() / 3L), maxTurnSpeed.get(), 0f));
                miningRot.start(serverYaw, serverPitch, nowMs());
            }
        } else {
            // No mining rotation: track the vanilla crosshair, still keep a
            // target for the attack-key logic and render.
            serverYaw = mc.player.getYaw();
            serverPitch = mc.player.getPitch();
            rot.sync(serverYaw, serverPitch);
            if (miningRot != null) miningRot.clear();
            driveRotation = false;
            crosshairOnTarget = true; // manual aim: never gate the break
            sweep.tick(serverYaw, serverPitch, candidates, !breakPaused);
        }

        targetBlock = sweep.targetId() == SweepAimController.NO_TARGET
            ? null : BlockPos.fromLong(sweep.targetId());
        if (renderNextTarget.get()) findNextTarget(); else nextTarget = null;

        if (tapCooldown > 0) tapCooldown--;

        if (breakPaused) {
            // Walking: keep aiming (above) but hold LMB up — do not break, and
            // do not force sneak (it would fight the walk).
            mineBlockHold(false);
        } else {
            switch (mineMode.get()) {
                case Hold ->
                    // Hold means hold: LMB stays down for the entire MINING state.
                    // Releasing it even for one tick — a crosshair raycast flicker, a
                    // retarget gap — reads as a separate click and resets vanilla
                    // break progress, so blocks never finish and get cycled through.
                    mineBlockHold(true);
                case Click -> {
                    BlockPos crosshair = getCrosshairBlock();
                    if (crosshair != null && blocksToMineSet.contains(crosshair)) {
                        tapOnce(crosshair);
                    }
                }
                case Adaptive -> tickAdaptiveBreak();
            }

            if (useSneak.get() && mc.options != null) {
                mc.options.sneakKey.setPressed(true);
            }
        }
    }

    private List<SweepAimController.Candidate> collectAimCandidates() {
        List<SweepAimController.Candidate> candidates = new ArrayList<>();
        if (mc.player == null || mc.world == null) return candidates;

        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        double rangeSq = range.get() * range.get();

        // Top-down: blocks below the feet are the floor the player stands
        // on. Mining them while a NEAR at-or-above mass is still walkable digs
        // a pit the player cannot climb out of, stranding the upper blocks
        // unmined — the floor unlocks when the remaining walkable work is
        // itself below (layer descent, cleanup) or the upper mass is too far
        // to be stranded from (flat field: dig down where you stand).
        BlockPos walkTarget = findWalkTarget();
        boolean digDownAllowed = floorMiningAllowed(walkTarget);

        for (BlockPos pos : blocksToMine) {
            if (pos.getY() < playerPos.getY() && !digDownAllowed) continue;

            Vec3d blockCenter = Vec3d.ofCenter(pos);
            double distSq = eyePos.squaredDistanceTo(blockCenter);
            if (distSq > rangeSq) continue;

            BlockEval e = evalAt(playerPos, pos);
            if (e.state.isAir()) continue;
            if (e.hardness < 0) continue;

            if (e.breakDelta <= 0f) continue; // current tool cannot make progress

            if (!e.accessible) continue;
            // The sweep aims at the exact point the visibility raycast passed,
            // so the crosshair is guaranteed to land on this block and not on
            // whatever is in front of it.
            Vec3d aimPoint = visibleAimPoint(pos);
            if (aimPoint == null) continue;

            int breakTicks = e.breakTicks;
            // MightyMiner-style selection cost (non-angular part; the sweep adds
            // the angular term with coefficient 1, and priority == 1). breakTicks
            // stands in for hardness/miningSpeed. Floor blocks still go last: mine
            // everything at eye level first, then take the ground out from under
            // yourself (our dig-down safety, absent from MightyMiner).
            float costBias = breakTicks * MINING_COEF + (float) distSq * DISTANCE_COEF;
            if (pos.getY() < playerPos.getY()) {
                costBias += (playerPos.getY() - pos.getY()) * 10f;
            }

            candidates.add(new SweepAimController.Candidate(
                pos.asLong(), getYaw(aimPoint), getPitch(aimPoint), costBias, breakTicks));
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
     */
    private boolean hasMineableCandidate() {
        if (mc.player == null || mc.world == null) return false;

        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        double rangeSq = range.get() * range.get();
        boolean digDownAllowed = floorMiningAllowed(findWalkTarget());

        for (BlockPos pos : blocksToMine) {
            if (pos.getY() < playerPos.getY() && !digDownAllowed) continue;
            if (eyePos.squaredDistanceTo(Vec3d.ofCenter(pos)) > rangeSq) continue;

            BlockState blockState = mc.world.getBlockState(pos);
            if (blockState.isAir() || blockState.getHardness(mc.world, pos) < 0) continue;
            if (blockState.calcBlockBreakingDelta(mc.player, mc.world, pos) <= 0f) continue;
            if (!isBlockAccessible(playerPos, pos)) continue;
            if (visibleAimPoint(pos) == null) continue;

            return true;
        }
        return false;
    }

    private static long nowMs() {
        return System.nanoTime() / 1_000_000L;
    }

    /** Sample the rotation driver by wall-clock time and apply it to the player.
     *  Runs every rendered frame so aiming is smooth regardless of the tick
     *  rate; the tick only decides the target and schedules the motion. */
    private void applyRotationFrame() {
        if (mc.player == null || !driveRotation) return;

        long now = nowMs();
        float yaw, pitch;

        if (state == MinerState.MINING) {
            // Mining uses the eased block-to-block transition. While a transition
            // is in flight, sample it; once it arrives (or before the first one
            // is scheduled) hold the last applied look so the head never snaps.
            if (miningRot != null && miningRot.active()) {
                EaseRotation.Aim a = miningRot.sample(now);
                yaw = a.yaw();
                pitch = MathHelper.clamp(a.pitch(), minPitch.get().floatValue(), clampMaxPitch);
            } else {
                yaw = serverYaw;
                pitch = serverPitch;
            }
        } else {
            // Walking/returning: the bounded-rate FOLLOW turn toward the path.
            if (rot == null) return;
            RotationController.Aim a = rot.sample(now, rotTargetYaw, rotTargetPitch);
            yaw = a.yaw();
            pitch = a.pitch();
        }

        mc.player.setYaw(yaw);
        mc.player.setPitch(pitch);
        serverYaw = yaw;
        serverPitch = pitch;
        // Record the applied mining look so restoreRotation on deactivate snaps
        // back to where the crosshair actually ended.
        lastMiningYaw = yaw;
        lastMiningPitch = pitch;
    }

    // =========================================================================
    // State: WALKING
    // =========================================================================

    private void tickWalking() {
        if (mc.player == null || mc.world == null) return;

        BlockPos walkTarget = findWalkTarget();
        if (walkTarget == null) {
            // Walk targets exhausted - mine whatever is still workable here.
            if (hasMineableCandidate()) {
                setState(MinerState.MINING);
                tickMining();
            } else {
                setState(MinerState.IDLE);
            }
            return;
        }

        // Set nextTarget for render
        nextTarget = walkTarget;

        // Mine instead of walking under the same rule as IDLE — an asymmetric
        // guard here re-strands the player, because tickMining exits to WALKING
        // on an empty sweep and this is where it lands. See mineBeatsWalk.
        if (mineBeatsWalk(findBestReachableBlock(), walkTarget) && hasMineableCandidate()) {
            setState(MinerState.MINING);
            tickMining();
            return;
        }

        // Decide: pathfinder or simple movement
        if (usePathfinder.get() && autoWalk.get()) {
            if (checkNoProgress(walkTarget)) {
                // Not getting any closer for 3s - give up this cluster and mine
                // whatever is reachable instead of re-picking another far one.
                giveUpWalk(walkTarget);
                return;
            }
            handlePathfinding(walkTarget);
        } else {
            // Walk to a spot the block is minable from, not to the block
            // itself: walking under a ceiling block wedges the player below it.
            BlockPos standSpot = miningSpotFor(walkTarget);
            if (standSpot == null) {
                excludeWalkColumn(walkTarget);
                releaseAllKeys();
                // No spot to work this column from: mine workable blocks here
                // rather than idling against an unworkable target.
                if (hasMineableCandidate()) {
                    setState(MinerState.MINING);
                    tickMining();
                }
                return;
            }
            // Standing on the mining spot is as close as it gets - sweep from
            // here even if the mass gate distance is not met (ceiling blocks).
            double spotDx = standSpot.getX() + 0.5 - mc.player.getX();
            double spotDz = standSpot.getZ() + 0.5 - mc.player.getZ();
            if (spotDx * spotDx + spotDz * spotDz <= 1.0 && hasMineableCandidate()) {
                releaseAllKeys();
                setState(MinerState.MINING);
                tickMining();
                return;
            }
            if (checkNoProgress(standSpot)) {
                giveUpWalk(walkTarget);
                return;
            }
            // moveToward() pre-rotates toward the stand spot via the frame driver
            // and gates forward on facing, so it never crabs sideways.
            moveToward(standSpot);
        }
    }

    /**
     * Progress-based stuck detection: strafe/back-off oscillation and jumping
     * in place keep the player moving without ever getting closer, so
     * tick-to-tick displacement cannot detect them. Stuck = the horizontal
     * distance to the destination has not improved for WALKING_STUCK_THRESHOLD
     * ticks.
     */
    private boolean checkNoProgress(BlockPos dest) {
        if (!dest.equals(progressDest)) {
            progressDest = dest;
            bestProgressDist = Double.MAX_VALUE;
            walkingStuckTicks = 0;
        }
        double dx = dest.getX() + 0.5 - mc.player.getX();
        double dz = dest.getZ() + 0.5 - mc.player.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);
        if (dist < bestProgressDist - 0.05) {
            bestProgressDist = dist;
            walkingStuckTicks = 0;
            return false;
        }
        if (++walkingStuckTicks < WALKING_STUCK_THRESHOLD) return false;
        walkingStuckTicks = 0;
        return true;
    }

    // =========================================================================
    // State: RETURNING
    // =========================================================================

    private void tickReturning() {
        if (mc.player == null || mc.world == null) return;

        BlockPos playerPos = mc.player.getBlockPos();

        // Check if back inside area
        if (isInsideMiningArea(playerPos)) {
            setState(MinerState.IDLE);
            return;
        }

        // Check if we can mine from here (even though outside area)
        if (hasMineableCandidate()) {
            setState(MinerState.MINING);
            tickMining();
            return;
        }

        // Find return target if needed
        if (returnTarget == null) {
            returnTarget = findReturnTarget(playerPos);
            if (returnTarget == null) {
                // Can't find return target - try area center
                returnTarget = getAreaCenter();
            }
        }

        if (returnTarget == null) {
            setState(MinerState.IDLE);
            return;
        }

        // Stuck detection for returning too (progress-based, see tickWalking)
        if (checkNoProgress(returnTarget)) {
            // Give up returning, try mining from here
            setState(MinerState.IDLE);
            return;
        }

        // Move toward return target
        if (usePathfinder.get() && autoWalk.get()) {
            handlePathfinding(returnTarget);
        } else {
            // moveToward() pre-rotates via the frame driver and gates forward on facing.
            moveToward(returnTarget);
        }
    }

    // =========================================================================
    // Should Return Check
    // =========================================================================

    private boolean shouldReturn() {
        if (!useArea.get() || !returnToArea.get()) return false;
        if (mc.player == null) return false;

        BlockPos playerPos = mc.player.getBlockPos();
        if (isInsideMiningArea(playerPos)) return false;

        // If we can still mine blocks from outside the area, don't return
        if (findBestReachableBlock(false) != null) return false;

        // Check if we're within return distance
        double distToArea = getDistanceToArea(playerPos);
        return distToArea <= maxReturnDistance.get();
    }

    // =========================================================================
    // Block Scanning
    // =========================================================================

    private void scanBlocks() {
        blocksToMine.clear();
        blocksToMineSet.clear();
        if (mc.player == null || mc.world == null) return;

        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();

        double extendedRange = range.get() * 3;
        double extendedRangeSq = extendedRange * extendedRange;

        int minX, minY, minZ, maxX, maxY, maxZ;

        if (useArea.get()) {
            minX = Math.min(pos1.get().getX(), pos2.get().getX());
            minY = Math.min(pos1.get().getY(), pos2.get().getY());
            minZ = Math.min(pos1.get().getZ(), pos2.get().getZ());
            maxX = Math.max(pos1.get().getX(), pos2.get().getX());
            maxY = Math.max(pos1.get().getY(), pos2.get().getY());
            maxZ = Math.max(pos1.get().getZ(), pos2.get().getZ());
        } else {
            int radius = (int) Math.ceil(extendedRange);
            minX = playerPos.getX() - radius;
            minY = playerPos.getY() - radius;
            minZ = playerPos.getZ() - radius;
            maxX = playerPos.getX() + radius;
            maxY = playerPos.getY() + radius;
            maxZ = playerPos.getZ() + radius;
        }

        // Layer bounds
        int layerMinY = minY;
        int layerMaxY = maxY;
        if (useArea.get() && layerMining.get()) {
            int[] bounds = getCurrentLayerBounds();
            if (bounds != null) {
                layerMinY = bounds[0];
                layerMaxY = bounds[1];
            }
        }

        // Hoisted out of the ~24k-cell loop (settings don't change mid-scan);
        // the area-mode distance branch was dead (`useArea && !useArea`), so the
        // per-cell distance is only needed — and only computed — in radius mode.
        boolean area = useArea.get();
        ListMode mode = listMode.get();
        var wl = whitelist.get();
        var bl = blacklist.get();
        final double eyeX = eyePos.x, eyeY = eyePos.y, eyeZ = eyePos.z;
        BlockPos.Mutable probe = new BlockPos.Mutable();

        for (int x = minX; x <= maxX; x++) {
            for (int y = layerMinY; y <= layerMaxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if (!area) {
                        double cx = x + 0.5 - eyeX, cy = y + 0.5 - eyeY, cz = z + 0.5 - eyeZ;
                        if (cx * cx + cy * cy + cz * cz > extendedRangeSq) continue;
                    }

                    probe.set(x, y, z);
                    BlockState blockState = mc.world.getBlockState(probe);
                    if (blockState.isAir()) continue;
                    if (blockState.getHardness(mc.world, probe) < 0) continue;

                    Block block = blockState.getBlock();
                    if (mode == ListMode.Whitelist && !wl.contains(block)) continue;
                    if (mode == ListMode.Blacklist && bl.contains(block)) continue;

                    blocksToMine.add(probe.toImmutable());
                }
            }
        }

        // Sort by distance, penalize blocks above player when jump is disabled.
        // Key is computed inline (no Vec3d.ofCenter allocation per comparison).
        // eyeX/eyeY/eyeZ hoisted above the scan loop are reused here.
        final boolean penalizeUp = !allowJump.get();
        final int refY = playerPos.getY();
        blocksToMine.sort(Comparator.comparingDouble(pos -> {
            double dx = pos.getX() + 0.5 - eyeX;
            double dy = pos.getY() + 0.5 - eyeY;
            double dz = pos.getZ() + 0.5 - eyeZ;
            double baseDist = dx * dx + dy * dy + dz * dz;
            if (penalizeUp && pos.getY() > refY) {
                baseDist += 1000.0 * (pos.getY() - refY);
            }
            return baseDist;
        }));

        blocksToMineSet.addAll(blocksToMine);

        // Staleness backstop: a periodic rescan (>= every SCAN_INTERVAL, or
        // EMPTY_SCAN_INTERVAL ticks while idle) refreshes the cross-tick
        // aim/eval caches so any world change not caught by the onTick
        // eye-move/tool-change/break-watch triggers is bounded to this window.
        evalMemo.clear();
        aimPointMemo.clear();
    }

    // =========================================================================
    // Target Selection
    // =========================================================================

    private BlockPos findBestReachableBlock() {
        return findBestReachableBlock(true);
    }

    /**
     * @param gateAirborne when true, mid-air only insta-breakable blocks count
     *   as reachable (stops jump-and-swing loops on the MINING entry paths).
     *   shouldReturn passes false: an already-active MINING state must survive
     *   airborne blips, or every hop would release LMB and reset progress.
     */
    private BlockPos findBestReachableBlock(boolean gateAirborne) {
        if (mc.player == null || mc.world == null || blocksToMine.isEmpty()) return null;

        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        double rangeSq = range.get() * range.get();
        // Water and ladders are not "mid-jump": the player holds position and
        // mines fine there (break delta is penalized ~5x afloat and would
        // wrongly fail the insta check forever).
        boolean airborne = gateAirborne && !mc.player.isOnGround()
            && !mc.player.isTouchingWater() && !mc.player.isClimbing();

        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        // At-or-above-feet blocks outrank the floor regardless of distance:
        // the block underfoot is always the nearest one, and picking it first
        // is what dug the player into pits below the remaining mass.
        boolean bestIsUpper = false;

        for (BlockPos pos : blocksToMine) {
            boolean upper = pos.getY() >= playerPos.getY();
            if (bestIsUpper && !upper) continue;

            Vec3d blockCenter = Vec3d.ofCenter(pos);
            double distSq = eyePos.squaredDistanceTo(blockCenter);
            if (distSq > rangeSq) continue;
            if (upper == bestIsUpper && distSq >= bestDistSq) continue;

            BlockEval e = evalAt(playerPos, pos);
            if (e.state.isAir()) continue;
            if (e.hardness < 0) continue;

            // Mid-air a block is only worth targeting when it insta-breaks:
            // slower tools cannot finish before landing, which caused an
            // endless jump-and-swing loop against blocks visible only at the
            // jump apex.
            if (airborne && e.breakDelta < 1.0F) continue;

            if (!e.accessible) continue;
            if (!reachableFromEye(pos)) continue;

            best = pos;
            bestDistSq = distSq;
            bestIsUpper = upper;
        }

        return best;
    }

    /**
     * Where to walk when nothing is reachable: the densest cluster of
     * remaining blocks, not the nearest single block. Walking to lone
     * stragglers produces the half-block-shuffle-and-nibble pattern; a real
     * player walks to the big mass and mines it out. Score = blocks within a
     * 5x5x5 box minus a distance penalty. The winner is cached briefly — the
     * scan is O(n * 125) — and recomputed when it breaks, gets excluded or
     * goes stale.
     */
    private BlockPos findWalkTarget() {
        if (walkTargetTickValid) return walkTargetTick;
        walkTargetTick = computeWalkTarget();
        walkTargetTickValid = true;
        return walkTargetTick;
    }

    private BlockPos computeWalkTarget() {
        if (mc.player == null || blocksToMine.isEmpty()) return null;

        if (walkTargetCached != null
            && ++walkTargetCacheAge <= WALK_TARGET_CACHE_TICKS
            && blocksToMineSet.contains(walkTargetCached)
            && !walkExclusions.isExcluded(walkTargetCached.asLong())) {
            return walkTargetCached;
        }
        walkTargetCacheAge = 0;
        walkTargetCached = null;

        BlockPos best = scanWalkTarget();

        // Safety valve: a session-long build-up of walk-target exclusions can
        // bury every workable mass so the scan finds nothing and the miner idles
        // until 30s TTLs expire — the "toggle it off/on to reposition again" bug
        // in the default (non-layer) config, where nothing else clears the set.
        // When starved, wipe the exclusions once (rate-limited) and re-scan: the
        // automatic equivalent of a manual toggle.
        if (WalkStarvationPolicy.shouldClearExclusions(
                best == null, walkExclusions.size(), walkExclusionClearCooldown)) {
            walkExclusions.clear();
            walkExclusionClearCooldown = WALK_EXCLUSION_CLEAR_COOLDOWN;
            best = scanWalkTarget();
        }

        walkTargetCached = best;
        return best;
    }

    /**
     * Score every non-excluded, surface-exposed block by cluster density (minus
     * distance and top-down penalties) and return the best walk target, or null
     * if none qualifies. Extracted from {@link #computeWalkTarget()} so the
     * exclusion safety valve can re-run it after a clear. Caller guarantees
     * {@code mc.player != null} and a non-empty {@code blocksToMine}.
     */
    private BlockPos scanWalkTarget() {
        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        BlockPos best = null;
        double bestScore = -Double.MAX_VALUE;
        BlockPos bestNoJump = null;
        double bestNoJumpScore = -Double.MAX_VALUE;
        BlockPos.Mutable probe = new BlockPos.Mutable();

        for (BlockPos pos : blocksToMine) {
            if (walkExclusions.isExcluded(pos.asLong())) continue;
            // Buried interior blocks score highest on cluster density but have
            // no exposed face to stand at or aim for: walking to them cycles
            // through no-stand-spot exclusions. Approach the mass by its
            // surface — the face of a thick wall scores nearly as high.
            if (!hasAirNeighbor(pos)) continue;

            int cluster = 0;
            for (int dx = -2; dx <= 2; dx++) {
                for (int dy = -2; dy <= 2; dy++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        probe.set(pos.getX() + dx, pos.getY() + dy, pos.getZ() + dz);
                        if (blocksToMineSet.contains(probe)) cluster++;
                    }
                }
            }
            double dist = Math.sqrt(eyePos.squaredDistanceTo(Vec3d.ofCenter(pos)));
            double score = cluster - dist * 0.5;
            // Top-down: clusters below the feet are a one-way trip (the mass
            // left above may become unclimbable), so the floor is walked to
            // last. Clusters so high their base can't be worked from the
            // ground are docked too — straight-line walking can't scale them.
            if (pos.getY() < playerPos.getY()) {
                score -= (playerPos.getY() - pos.getY()) * 1.5;
            } else if (pos.getY() > playerPos.getY() + 2) {
                score -= (pos.getY() - playerPos.getY() - 2) * 2.0;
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

        // Prefer no-jump clusters unless they are clearly worse
        if (!allowJump.get() && bestNoJump != null && bestNoJumpScore >= bestScore - 4.0) {
            best = bestNoJump;
        }
        return best;
    }

    private boolean hasAirNeighbor(BlockPos pos) {
        if (mc.world == null) return true;
        for (Direction d : Direction.values()) {
            if (mc.world.getBlockState(pos.offset(d)).isAir()) return true;
        }
        return false;
    }

    private void findNextTarget() {
        nextTarget = null;
        if (mc.player == null || mc.world == null || targetBlock == null) return;

        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        double rangeSq = range.get() * range.get();
        double bestDistSq = Double.MAX_VALUE;

        for (BlockPos pos : blocksToMine) {
            if (pos.equals(targetBlock)) continue;

            Vec3d blockCenter = Vec3d.ofCenter(pos);
            double distSq = eyePos.squaredDistanceTo(blockCenter);
            if (distSq > rangeSq || distSq >= bestDistSq) continue;

            BlockEval e = evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0) continue;
            if (!e.accessible) continue;
            if (!reachableFromEye(pos)) continue;

            nextTarget = pos;
            bestDistSq = distSq;
        }
    }

    // =========================================================================
    // Unified Movement
    // =========================================================================

    private void moveToward(BlockPos target) {
        if (mc.player == null || mc.world == null || mc.options == null) return;

        BlockPos playerPos = mc.player.getBlockPos();
        double dx = target.getX() + 0.5 - mc.player.getX();
        double dz = target.getZ() + 0.5 - mc.player.getZ();
        double horizontalDist = Math.sqrt(dx * dx + dz * dz);

        // Already close enough - use small threshold so we get close enough for mining
        if (horizontalDist < 0.5) {
            mc.options.forwardKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
            mc.options.sprintKey.setPressed(false);
            return;
        }

        // Pre-rotate toward the target heading via the frame driver, and hold
        // forward until the body is roughly aligned so we never crab sideways.
        float targetYaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
        float walkPitch = WalkMath.computeWalkPitch(mc.player.getEyeY(), target.getY() + 1.0, horizontalDist);
        turnTowardWalk(targetYaw, walkPitch);

        if (!WalkMath.facingHeading(mc.player.getYaw(), targetYaw, 30f)) {
            mc.options.forwardKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
            mc.options.sprintKey.setPressed(false);
            return;
        }

        // Check for obstacles
        BlockPos inFront = playerPos.offset(mc.player.getHorizontalFacing());
        BlockState frontState = mc.world.getBlockState(inFront);
        boolean blocked = (!frontState.isAir() && frontState.isSolidBlock(mc.world, inFront))
            || mc.player.horizontalCollision;

        if (blocked) {
            mc.options.forwardKey.setPressed(false);
            mc.options.sprintKey.setPressed(false);

            // Try to strafe around obstacle
            BlockPos leftPos = playerPos.offset(mc.player.getHorizontalFacing().rotateYCounterclockwise());
            BlockPos rightPos = playerPos.offset(mc.player.getHorizontalFacing().rotateYClockwise());
            boolean leftOpen = mc.world.getBlockState(leftPos).isAir() && mc.world.getBlockState(leftPos.up()).isAir();
            boolean rightOpen = mc.world.getBlockState(rightPos).isAir() && mc.world.getBlockState(rightPos.up()).isAir();

            if (leftOpen && !rightOpen) {
                mc.options.leftKey.setPressed(true);
                mc.options.rightKey.setPressed(false);
            } else if (rightOpen && !leftOpen) {
                mc.options.leftKey.setPressed(false);
                mc.options.rightKey.setPressed(true);
            } else if (leftOpen) {
                boolean goLeft = (System.currentTimeMillis() / 500) % 2 == 0;
                mc.options.leftKey.setPressed(goLeft);
                mc.options.rightKey.setPressed(!goLeft);
            } else {
                mc.options.backKey.setPressed(true);
            }

            // Jump over obstacle only if allowed and possible
            if (allowJump.get() && mc.player.isOnGround()) {
                boolean solidInFront = !frontState.isAir();
                boolean airAbove = mc.world.getBlockState(inFront.up()).isAir()
                    && mc.world.getBlockState(inFront.up(2)).isAir();
                mc.options.jumpKey.setPressed(solidInFront && airAbove);
            } else {
                mc.options.jumpKey.setPressed(false);
            }
            return;
        }

        // Clear strafe keys when moving forward
        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
        mc.options.backKey.setPressed(false);

        // Walk forward
        mc.options.forwardKey.setPressed(true);
        mc.options.sprintKey.setPressed(allowSprint.get());
        mc.options.jumpKey.setPressed(false);

        // Sneak if configured
        if (useSneak.get()) {
            mc.options.sneakKey.setPressed(true);
        }
    }

    // =========================================================================
    // Pathfinding
    // =========================================================================

    /** Returns whether a break adjacent to the remaining path happened since the
     *  last check, clearing the flag so it is only consumed once per event. */
    private boolean consumeBrokeNearPathFlag() {
        boolean b = brokeNearPath;
        brokeNearPath = false;
        return b;
    }

    private void handlePathfinding(BlockPos target) {
        if (mc.player == null) return;

        BlockPos playerPos = mc.player.getBlockPos();
        Vec3d eyePos = mc.player.getEyePos();
        double rangeSq = range.get() * range.get();
        double miningDistSq = miningDistance.get() * miningDistance.get();

        // Count reachable blocks within mining distance
        int blocksWithinMiningDist = 0;
        for (BlockPos block : blocksToMine) {
            Vec3d blockCenter = Vec3d.ofCenter(block);
            double distSq = eyePos.squaredDistanceTo(blockCenter);
            if (distSq <= miningDistSq && distSq <= rangeSq && reachableFromEye(block)) {
                blocksWithinMiningDist++;
            }
        }

        // If we have reachable blocks, check minBlocksToMove threshold
        if (blocksWithinMiningDist > 0) {
            if (initialBlocksInRange == 0) initialBlocksInRange = blocksWithinMiningDist;

            double remainingPercent = (blocksWithinMiningDist * 100.0) / Math.max(initialBlocksInRange, 1);
            if (remainingPercent > (100.0 - minBlocksToMove.get())) {
                // Still mining - stop moving
                if (pathExecutor != null && pathExecutor.isActive()) {
                    pathExecutor.stop();
                    pathExecutor.releaseAllKeys();
                } else {
                    // The direct-reposition fast-path drives movement via
                    // moveToward with the executor stopped, so its forward/sprint
                    // keys are not the executor's to release — clear them here, or
                    // the player keeps walking while we mean to hold and mine.
                    releaseAllKeys();
                }
                return;
            }
            initialBlocksInRange = 0;
        } else {
            initialBlocksInRange = 0;
        }

        // Trivial reposition on simple terrain: walk straight there this tick,
        // skipping the off-thread route round-trip + pathCooldown that make a
        // one-step hop feel sluggish. Far / obstructed / steep targets fall
        // through to the A* path below unchanged.
        if (tryDirectReposition(target)) return;

        // Cooldown between path calculations
        if (pathCooldown > 0) {
            pathCooldown--;
            if (pathExecutor != null && pathExecutor.isActive()) {
                PathExecutor.MovementInput input = pathExecutor.tick();
                applyPathfindingMovement(input);
            } else {
                // No path is executing during the cooldown (post-failure/stuck or
                // waiting on the next search) — creep straight toward the target
                // instead of standing frozen, so the approach never dead-times.
                moveToward(target);
            }
            return;
        }

        // Fall back to simple movement after too many failures
        if (pathFailures >= MAX_PATH_FAILURES) {
            moveToward(target);
            // Exponential backoff: 10 * 2^failures ticks
            pathCooldown = Math.min(10 * (1 << pathFailures), 80);
            pathFailures = 0;
            return;
        }

        // Stuck detection
        boolean stuck = pathExecutor != null && pathExecutor.isActive() && pathExecutor.isStuck();
        if (stuck) {
            pathExecutor.stop();
            pathExecutor.releaseAllKeys();
            pathFailures++;
            pathCooldown = 10;
            return;
        }

        // Recompute only on a real trigger (target changed, obstacle broke near the
        // path, stuck, or no active path); otherwise reuse the path already in flight.
        boolean targetChanged = PathReuse.targetChanged(lastRequestedTarget, target);
        boolean noActivePath = pathExecutor == null || !pathExecutor.isActive();
        boolean brokeNearPath = consumeBrokeNearPathFlag();

        if (targetChanged) {
            pathFailures = 0;
            // A search still running for the previous target is now stale — cancel
            // it so the worker frees up for the new one instead of finishing a
            // route we will discard on the generation guard anyway.
            if (pathService != null) {
                pathService.bumpGeneration();
                pathService.requestStop();
            }
        }

        if (PathReuse.shouldRecompute(targetChanged, brokeNearPath, stuck, noActivePath)) {
            calculatePath(target);
        }

        // Execute path
        if (pathExecutor != null && pathExecutor.isActive()) {
            PathExecutor.MovementInput input = pathExecutor.tick();
            applyPathfindingMovement(input);
        } else {
            // The async search just submitted above has not fed the executor yet
            // (initial start after IDLE, right after a path completed, or after a
            // stuck-stop): rather than stand frozen for the worker round-trip plus
            // an mc.execute hop, creep straight toward the target this tick. The
            // executor overrides this within a few ticks once applyPathResult sets
            // the path. Same degraded-mode call as the max-path-failures fallback.
            moveToward(target);
        }
    }

    /**
     * Instant reposition on trivial terrain. When the stand spot for
     * {@code target} is one flat step away or a single block up/down and the
     * straight corridor to it is clear, walk there this tick with simple
     * movement — skipping the off-thread stand-spot search, A*, and pathCooldown
     * that make a one-step hop feel sluggish. Only fires while WALKING (the
     * RETURNING target is a raw stand position, not a block to find a spot for).
     * Returns true when it drove movement this tick (caller returns); false to
     * fall through to the normal off-thread pathfinding.
     */
    private boolean tryDirectReposition(BlockPos target) {
        if (mc.player == null || mc.world == null) return false;
        if (state != MinerState.WALKING) return false;

        // Cheap pre-gate on the TARGET so we never run the (main-thread)
        // stand-spot search for a far cluster just to reject it — that is the
        // cost the off-thread route computation exists to avoid.
        double tdx = target.getX() + 0.5 - mc.player.getX();
        double tdz = target.getZ() + 0.5 - mc.player.getZ();
        double preGate = range.get() + 2.0;
        if (tdx * tdx + tdz * tdz > preGate * preGate) return false;

        BlockPos spot = miningSpotFor(target);
        if (spot == null) return false;

        BlockPos playerPos = mc.player.getBlockPos();
        double sdx = spot.getX() + 0.5 - mc.player.getX();
        double sdz = spot.getZ() + 0.5 - mc.player.getZ();
        double spotHorizSq = sdx * sdx + sdz * sdz;
        if (!DirectRepositionPolicy.isTrivial(playerPos.getY(), spot.getY(),
                spotHorizSq, DIRECT_REPOSITION_MAX_SQ)) {
            return false;
        }

        if (!directCorridorClear(playerPos, spot)) return false;

        // Trivial hop: drop any A* follow and walk straight there this tick.
        if (pathExecutor != null && pathExecutor.isActive()) {
            pathExecutor.stop();
            pathExecutor.releaseAllKeys();
        }
        // Don't let a later genuine recompute be suppressed as "same target":
        // clear the last requested target so the next non-trivial tick issues a
        // fresh search for this block.
        lastRequestedTarget = null;
        moveToward(spot);
        return true;
    }

    /**
     * Whether the straight horizontal line from {@code from} to {@code to} is
     * walkable: every sampled intermediate column has passable body space (feet
     * and head) at the higher of the two feet levels, where the body actually
     * passes before any single-block drop. Conservative — any blocked column
     * returns false so the caller falls back to A*.
     */
    private boolean directCorridorClear(BlockPos from, BlockPos to) {
        if (mc.world == null) return false;
        int dx = to.getX() - from.getX();
        int dz = to.getZ() - from.getZ();
        int steps = Math.max(Math.abs(dx), Math.abs(dz));
        if (steps == 0) return true; // same column
        int bodyY = Math.max(from.getY(), to.getY());
        for (int i = 1; i <= steps; i++) {
            int cx = from.getX() + Math.round((float) dx * i / steps);
            int cz = from.getZ() + Math.round((float) dz * i / steps);
            BlockPos feet = new BlockPos(cx, bodyY, cz);
            if (!ru.smole.addon.pathfinder.MovementHelper.canWalkThrough(mc.world, feet)) return false;
            if (!ru.smole.addon.pathfinder.MovementHelper.canWalkThrough(mc.world, feet.up())) return false;
        }
        return true;
    }

    private void calculatePath(BlockPos target) {
        if (mc.player == null || mc.world == null || pathfinder == null || pathService == null) return;
        // One search at a time: the PathExecutor keeps following the current path
        // while the next is computed, so we never block the tick waiting.
        if (pathService.isBusy()) return;

        BlockPos playerPos = mc.player.getBlockPos();
        Vec3d eyePos = mc.player.getEyePos();

        // Fast MAIN-THREAD accept: already standing at the cached mining spot and
        // the target is in reach — no search, no snapshot, no worker hop.
        BlockPos cachedSpot = standSpotTarget != null && standSpotTarget.equals(target) ? standSpotCache : null;
        if (cachedSpot != null && playerPos.getSquaredDistance(cachedSpot) < 2
                && eyePos.squaredDistanceTo(Vec3d.ofCenter(target)) <= range.get() * range.get()
                && reachableFromEye(target)) {
            pathFailures = 0;
            return;
        }

        // Capture the world (immutable chunk refs) + every scalar the worker needs
        // ON THE MAIN THREAD. The submitted job must never touch mc.world/mc.player.
        ChunkSnapshot snap = ChunkSnapshot.capture((ClientWorld) mc.world, playerPos, pathfindChunkRadius());
        double rangeVal = range.get();
        double miningDistanceVal = miningDistance.get();
        boolean smooth = smoothPath.get();
        int gen = pathService.bumpGeneration();
        final BlockPos fTarget = target, fPlayer = playerPos;
        final Vec3d fEye = eyePos;

        // Record the target this search is FOR: until it changes, the per-tick
        // recompute decision (PathReuse#targetChanged) must not cancel/re-issue
        // this in-flight search, so a multi-tick search can run to completion.
        lastRequestedTarget = target;

        pathService.submit(() -> {
            try {
                BlockStateAccessor a = new BlockStateAccessor(snap);
                WorldPathAccess access = new WorldPathAccess(a);
                BlockPos spot = findMiningPosition(a, access, fPlayer, fEye, fTarget, rangeVal, miningDistanceVal);
                if (spot == null) spot = findNearestSafePosition(access, fPlayer, fTarget);
                final BlockPos fSpot = spot;
                List<BlockPos> path = (spot == null) ? null
                    : pathfinder.findPath(access, fPlayer, spot, pathService::isStopRequested);
                final List<BlockPos> fPath = (path != null && smooth) ? pathfinder.smoothPath(access, path) : path;
                mc.execute(() -> applyPathResult(gen, fTarget, fSpot, fPath));
            } catch (Throwable t) {
                // A swallowed worker exception would look like a silent path failure
                // forever — surface it instead.
                SmoleAddon.LOG.error("SuperMiner off-thread path computation failed", t);
            }
        });
    }

    /**
     * Apply an off-thread route result on the CLIENT THREAD. All mutations of the
     * stand-spot cache, executor path and failure/cooldown counters happen here —
     * never on the worker. Stale results (target changed / module toggled since
     * the search started) are dropped via the generation guard.
     */
    private void applyPathResult(int gen, BlockPos target, BlockPos spot, List<BlockPos> path) {
        if (pathService == null || !pathService.isCurrent(gen)) return; // stale: target changed or deactivated
        if (pathExecutor == null) return;

        if (spot == null) {
            // Nowhere to stand that this block is minable from - drop the whole
            // scored cluster, not just this column: a column-only exclusion lets
            // findWalkTarget immediately re-nominate an adjacent block of the same
            // unworkable mass, submit another doomed search, and fixate here for a
            // string of pathCooldown idles. Excluding the neighbourhood the scan
            // scores on moves selection to a different mass (matches giveUpWalk).
            excludeWalkCluster(target);
            pathCooldown = 10;
            return;
        }

        if (path != null && !path.isEmpty()) {
            standSpotTarget = target;
            standSpotCache = spot;
            pathExecutor.setPath(path);
            pathFailures = 0;
            pathCooldown = 3;
        } else {
            pathFailures++;
            pathCooldown = 10;
        }
    }

    /**
     * Chunk radius to snapshot around the player before pathfinding: covers the
     * {@code range * 3} search reach used elsewhere plus slack for the
     * stand-spot scan box, converted from blocks to chunks.
     */
    private int pathfindChunkRadius() {
        return Math.max(2, (int) Math.ceil((range.get() * 3 + 16) / 16.0));
    }

    private void applyPathfindingMovement(PathExecutor.MovementInput input) {
        if (mc.options == null || mc.player == null) return;

        PathExecutor.MovementInput adjusted = new PathExecutor.MovementInput();
        adjusted.forward = input.forward;
        adjusted.strafe = input.strafe;
        adjusted.jump = allowJump.get() && input.jump;
        adjusted.sprint = input.sprint;
        pathExecutor.applyMovement(adjusted);

        // The executor steers relative to the body; somebody has to actually
        // turn the body toward the waypoint — this was the missing piece that
        // made path following walk off course. Skip the turn on the tick the
        // path finishes: tick() then returns a default input (targetYaw 0).
        if (pathExecutor.isActive()) {
            turnTowardWalk(input.predictedYaw, input.targetPitch);
        }

        if (useSneak.get()) {
            mc.options.sneakKey.setPressed(true);
        }
    }

    /** Bounded-speed body turn used while WALKING/RETURNING (independent of the
     *  `rotate` setting): the tick sets the follow target + rate, the frame
     *  handler applies it smoothly. */
    private void turnTowardWalk(float targetYaw, float targetPitch) {
        // Cap the cruise at max-turn-speed, the same ceiling the mining turn
        // respects. Without it the walk FOLLOW whips at rotationSpeed*20*1.5
        // (750 deg/s by default) — ~3x the softened mining speed — so leaving a
        // block to face another target snapped where the mining sweeps were
        // gentle. 0 = no cap (old fast turn).
        float cruise = RotationController.cappedCruise(
            rotationSpeed.get().floatValue() * 20f * WALK_TURN_MULTIPLIER, maxTurnSpeed.get());
        // Anchor a fresh walk turn to the LIVE look. rot's follow anchor only
        // advances while walking (applyRotationFrame samples it); across a MINING
        // stretch it freezes at the mining-entry heading while the sweep drives
        // the real head far away. Starting follow from that stale anchor snapped
        // the view to a random side for one frame before easing to the path — the
        // "flick to the side on a new path". followFrom re-anchors on REST->FOLLOW
        // only, so an in-progress walk turn keeps easing uninterrupted.
        rot.followFrom(cruise, mc.player.getYaw(), mc.player.getPitch());
        rotTargetYaw = targetYaw;
        rotTargetPitch = targetPitch;
        driveRotation = true;
    }

    // =========================================================================
    // Mining Actions
    // =========================================================================

    /** Whether the block under the crosshair right now is one we're allowed to
     *  mine (present in the scanned, filtered mine set). The break key is gated
     *  on this so a Whitelist user never breaks a non-listed block that the
     *  humanized head grazes between targets. */
    private boolean crosshairOnWantedBlock() {
        BlockPos cb = getCrosshairBlock();
        return cb != null && blocksToMineSet.contains(cb);
    }

    private void mineBlockHold(boolean shouldHold) {
        if (mc.player == null || mc.world == null) return;

        // Never break a block that isn't in the mine list. Vanilla breaks
        // whatever the crosshair rests on, and the humanized head can graze a
        // non-whitelisted neighbour mid-sweep — so in Whitelist mode it could
        // break the wrong block. Gate the actual key on the crosshair block being
        // one we want. Releasing here only happens while the crosshair is OFF a
        // wanted block, so it never resets vanilla progress on a real target.
        if (shouldHold && !crosshairOnWantedBlock()) {
            shouldHold = false;
        }

        if (shouldHold) {
            // Handle hold reset
            if (holdReset.get() && mineMode.get() == MineMode.Hold) {
                holdResetTimer++;
                int resetIntervalTicks = (int) (holdResetInterval.get() * 20);

                if (isInResetPause) {
                    resetPauseTicks++;
                    if (resetPauseTicks >= 2) {
                        isInResetPause = false;
                        resetPauseTicks = 0;
                        setAttackKeyPressed(true);
                        attackKeyPressed = true;
                    }
                    return;
                }

                if (holdResetTimer >= resetIntervalTicks) {
                    holdResetTimer = 0;
                    isInResetPause = true;
                    setAttackKeyPressed(false);
                    attackKeyPressed = false;
                    return;
                }
            }

            // AutoClicker-style hold: drive the vanilla attack key down every
            // tick and let vanilla's own continuous block-breaking handle it —
            // as the crosshair sweeps, vanilla breaks whatever block it lands
            // on and grazes neighbours. No timesPressed bump: that fires an
            // extra doAttack swing per press which reads as a discrete click on
            // a server; a purely held key is a clean hold, not a peck.
            mc.options.attackKey.setPressed(true);
            attackKeyPressed = true;
        } else {
            if (attackKeyPressed) {
                setAttackKeyPressed(false);
                attackKeyPressed = false;
            }
            holdResetTimer = 0;
            isInResetPause = false;
            resetPauseTicks = 0;
        }
    }

    /**
     * Adaptive break: classify the committed target, ask the cadence controller
     * what a human would do this tick, and drive the existing key primitives.
     * Timing stays vanilla — HOLD keeps the attack key down and vanilla accumulates
     * break progress; TAP registers a single click for instant blocks; WAIT lifts
     * the key during reaction delay / inter-block pause / waiting to land.
     */
    private void tickAdaptiveBreak() {
        // Did the block we were breaking last tick disappear (break) this tick?
        boolean blockJustBroke = false;
        if (breakTargetId != BreakCadenceController.NO_TARGET) {
            BlockPos prev = BlockPos.fromLong(breakTargetId);
            Block nowType = mc.world.getBlockState(prev).getBlock();
            if (nowType != breakTargetType) blockJustBroke = true;
        }

        long targetId = targetBlock != null
            ? targetBlock.asLong() : BreakCadenceController.NO_TARGET;

        boolean onGround = mc.player.isOnGround();
        BreakTier tier = BreakTier.MULTI_TICK;
        if (targetBlock != null) {
            BlockState ts = mc.world.getBlockState(targetBlock);
            float delta = ts.calcBlockBreakingDelta(mc.player, mc.world, targetBlock);
            tier = BreakTiming.classify(delta, onGround).tier();
        }

        BreakCadenceController.Config cfg = new BreakCadenceController.Config(
            humanize.get(), 0, reactionDelay.get(), 0, interBlockPause.get(),
            TAP_SETTLE_TICKS, maxAirborneWait.get());

        // Airborne mining stays a last resort: we never force it here. The
        // controller's own max-airborne-wait timeout is the "eventually mine in
        // the air" fallback when the player cannot get back on the ground.
        boolean allowAirborneBreak = false;

        BreakAction action = cadence.tick(cfg, targetId, tier, onGround,
            allowAirborneBreak, blockJustBroke, crosshairOnTarget);
        switch (action) {
            case HOLD -> mineBlockHold(true);
            case WAIT -> mineBlockHold(false);
            case TAP -> tapOnce(targetBlock);
        }

        // Remember the current target's identity for next-tick break detection.
        if (targetBlock != null) {
            breakTargetId = targetBlock.asLong();
            breakTargetType = mc.world.getBlockState(targetBlock).getBlock();
        } else {
            breakTargetId = BreakCadenceController.NO_TARGET;
            breakTargetType = null;
        }
    }

    /**
     * Register exactly one left-click (one {@code doAttack}) at the target,
     * self-guarded by {@link #tapCooldown} so calling it every tick still yields at
     * most one human-paced tap per settle window. Does not hold the key, so no
     * release bookkeeping is needed.
     */
    private void tapOnce(BlockPos pos) {
        if (pos == null || mc.player == null || mc.world == null) return;
        if (tapCooldown > 0) return;
        // A tap registers a click on whatever the crosshair hits — only allow it
        // when that block is one we want (same guard as the hold path).
        if (!crosshairOnWantedBlock()) return;
        KeyBinding attackKey = mc.options.attackKey;
        IKeyBindingAccessor accessor = (IKeyBindingAccessor) attackKey;
        accessor.setTimesPressed(accessor.getTimesPressed() + 1);
        tapCooldown = TAP_SETTLE_TICKS;
    }

    private void setAttackKeyPressed(boolean pressed) {
        KeyBinding attackKey = mc.options.attackKey;
        if (pressed) {
            if (!attackKey.isPressed()) {
                IKeyBindingAccessor accessor = (IKeyBindingAccessor) attackKey;
                accessor.setTimesPressed(accessor.getTimesPressed() + 1);
            }
            attackKey.setPressed(true);
        } else {
            attackKey.setPressed(false);
        }
    }

    // =========================================================================
    // Layer Mining
    // =========================================================================

    private void handleLayerProgression() {
        if (mc.player == null) return;

        // Recalculate layer if player is far from current one
        recalculateLayerIfNeeded();
        if (layerRestartCooldown > 0) layerRestartCooldown--;

        if (blocksToMine.isEmpty()) {
            if (tryNextLayer()) {
                scanBlocks();
                scanTicks = 0;
            } else {
                restartFromClosestLayer();
            }
        } else {
            // "Workable", not merely "reachable": a reachable-but-unmineable
            // block (floor vetoed by the dig-down rule, wrong tool) must still
            // count as stuck so the layer advances instead of hanging.
            boolean hasWorkable = hasMineableCandidate();
            if (!hasWorkable) {
                layerStuckCounter++;
                if (layerStuckCounter >= LAYER_STUCK_THRESHOLD) {
                    if (tryNextLayer()) {
                        scanBlocks();
                        scanTicks = 0;
                    } else {
                        restartFromClosestLayer();
                    }
                    layerStuckCounter = 0;
                }
            } else {
                layerStuckCounter = 0;
            }
        }
    }

    /**
     * The nearest layer that still contains mineable blocks (nearest empty
     * layer as a last resort, so callers always get a valid index). Plain
     * nearest-by-Y stranded the module after it finished the bottom: the
     * closest layer was the empty one it was standing in, while untouched
     * upper layers waited forever.
     */
    private int closestLayerToPlayer() {
        if (mc.player == null || !useArea.get() || !layerMining.get()) return 0;

        int playerY = mc.player.getBlockPos().getY();
        int totalLayers = getTotalLayers();
        Integer[] order = new Integer[totalLayers];
        for (int i = 0; i < totalLayers; i++) order[i] = i;
        java.util.Arrays.sort(order, Comparator.comparingInt(layer -> {
            int[] bounds = getLayerBounds(layer);
            if (playerY < bounds[0]) return bounds[0] - playerY + 5; // penalty for above
            if (playerY > bounds[1]) return playerY - bounds[1];
            return 0;
        }));

        for (int layer : order) {
            if (layerHasBlocks(layer)) return layer;
        }
        return order[0];
    }

    /** Whether any block in the layer passes the mining filter — early-outs
     *  on the first match, so full-area cost is paid only for spent layers. */
    private boolean layerHasBlocks(int layerIndex) {
        if (mc.world == null) return false;

        int[] bounds = getLayerBounds(layerIndex);
        int minX = Math.min(pos1.get().getX(), pos2.get().getX());
        int maxX = Math.max(pos1.get().getX(), pos2.get().getX());
        int minZ = Math.min(pos1.get().getZ(), pos2.get().getZ());
        int maxZ = Math.max(pos1.get().getZ(), pos2.get().getZ());
        BlockPos.Mutable pos = new BlockPos.Mutable();

        for (int y = bounds[0]; y <= bounds[1]; y++) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    pos.set(x, y, z);
                    BlockState state = mc.world.getBlockState(pos);
                    if (state.isAir()) continue;
                    if (state.getHardness(mc.world, pos) < 0) continue;
                    Block block = state.getBlock();
                    if (listMode.get() == ListMode.Whitelist && !whitelist.get().contains(block)) continue;
                    if (listMode.get() == ListMode.Blacklist && blacklist.get().contains(block)) continue;
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Layers only ever advance downward, so once the last one is consumed the
     * module would stand forever even after the server regenerates the mine.
     * When there is nothing left to progress to, restart from the nearest
     * layer that still has blocks (a no-op unless the index actually changes;
     * the cooldown stops rescan churn while the area is genuinely finished).
     */
    private void restartFromClosestLayer() {
        if (mc.player == null || !useArea.get() || !layerMining.get()) return;
        if (layerRestartCooldown > 0) return;

        int bestLayer = closestLayerToPlayer();
        if (bestLayer == currentLayerIndex) return;

        layerRestartCooldown = 100;
        currentLayerIndex = bestLayer;
        initialBlocksInRange = 0;
        layerStuckCounter = 0;
        walkExclusions.clear();
        walkTargetCached = null;
        scanBlocks();
        scanTicks = 0;
    }

    private void recalculateLayerIfNeeded() {
        if (mc.player == null || !useArea.get() || !layerMining.get()) return;

        int playerY = mc.player.getBlockPos().getY();
        int[] currentBounds = getCurrentLayerBounds();
        if (currentBounds == null) return;

        int distanceToLayer;
        if (playerY < currentBounds[0]) distanceToLayer = currentBounds[0] - playerY;
        else if (playerY > currentBounds[1]) distanceToLayer = playerY - currentBounds[1];
        else distanceToLayer = 0;

        // Re-pick the layer as soon as the player is clearly off it (mine
        // reset teleports, falls): the old fixed threshold of 10 blocks left
        // shallow mines stuck on a buried stale layer with nothing workable.
        if (distanceToLayer > Math.max(4, layerHeight.get() + 2)) {
            int bestLayer = closestLayerToPlayer();
            if (bestLayer != currentLayerIndex) {
                currentLayerIndex = bestLayer;
                initialBlocksInRange = 0;
                layerStuckCounter = 0;
                walkExclusions.clear();
                walkTargetCached = null;
                scanBlocks();
                scanTicks = 0;
            }
        }
    }

    private boolean tryNextLayer() {
        if (!useArea.get() || !layerMining.get()) return false;
        int nextLayer = currentLayerIndex + 1;
        if (nextLayer < getTotalLayers()) {
            currentLayerIndex = nextLayer;
            initialBlocksInRange = 0;
            layerStuckCounter = 0;
            walkExclusions.clear();
            walkTargetCached = null;
            return true;
        }
        return false;
    }

    private int getTotalLayers() {
        int minY = Math.min(pos1.get().getY(), pos2.get().getY());
        int maxY = Math.max(pos1.get().getY(), pos2.get().getY());
        int totalHeight = maxY - minY + 1;
        return (int) Math.ceil((double) totalHeight / layerHeight.get());
    }

    private int[] getCurrentLayerBounds() {
        if (!useArea.get() || !layerMining.get()) return null;
        int totalLayers = getTotalLayers();
        if (currentLayerIndex >= totalLayers) currentLayerIndex = totalLayers - 1;
        return getLayerBounds(currentLayerIndex);
    }

    private int[] getLayerBounds(int layerIndex) {
        int minY = Math.min(pos1.get().getY(), pos2.get().getY());
        int maxY = Math.max(pos1.get().getY(), pos2.get().getY());
        int lHeight = layerHeight.get();

        int layerMinY, layerMaxY;
        if (topToBottom.get()) {
            layerMaxY = maxY - (layerIndex * lHeight);
            layerMinY = Math.max(minY, layerMaxY - lHeight + 1);
        } else {
            layerMinY = minY + (layerIndex * lHeight);
            layerMaxY = Math.min(maxY, layerMinY + lHeight - 1);
        }
        return new int[]{layerMinY, layerMaxY};
    }

    // =========================================================================
    // Area Helpers
    // =========================================================================

    private boolean isInsideMiningArea(BlockPos pos) {
        if (!useArea.get()) return true;
        int minX = Math.min(pos1.get().getX(), pos2.get().getX());
        int minY = Math.min(pos1.get().getY(), pos2.get().getY());
        int minZ = Math.min(pos1.get().getZ(), pos2.get().getZ());
        int maxX = Math.max(pos1.get().getX(), pos2.get().getX());
        int maxY = Math.max(pos1.get().getY(), pos2.get().getY());
        int maxZ = Math.max(pos1.get().getZ(), pos2.get().getZ());
        return pos.getX() >= minX && pos.getX() <= maxX
            && pos.getY() >= minY && pos.getY() <= maxY
            && pos.getZ() >= minZ && pos.getZ() <= maxZ;
    }

    private double getDistanceToArea(BlockPos pos) {
        if (!useArea.get()) return 0;
        int minX = Math.min(pos1.get().getX(), pos2.get().getX());
        int minY = Math.min(pos1.get().getY(), pos2.get().getY());
        int minZ = Math.min(pos1.get().getZ(), pos2.get().getZ());
        int maxX = Math.max(pos1.get().getX(), pos2.get().getX());
        int maxY = Math.max(pos1.get().getY(), pos2.get().getY());
        int maxZ = Math.max(pos1.get().getZ(), pos2.get().getZ());

        int nearestX = MathHelper.clamp(pos.getX(), minX, maxX);
        int nearestY = MathHelper.clamp(pos.getY(), minY, maxY);
        int nearestZ = MathHelper.clamp(pos.getZ(), minZ, maxZ);

        double dx = pos.getX() - nearestX;
        double dy = pos.getY() - nearestY;
        double dz = pos.getZ() - nearestZ;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private BlockPos getAreaCenter() {
        if (!useArea.get()) return null;
        int cx = (pos1.get().getX() + pos2.get().getX()) / 2;
        int cy = (pos1.get().getY() + pos2.get().getY()) / 2;
        int cz = (pos1.get().getZ() + pos2.get().getZ()) / 2;
        return new BlockPos(cx, cy, cz);
    }

    private BlockPos findReturnTarget(BlockPos playerPos) {
        if (mc.world == null) return null;

        int minX = Math.min(pos1.get().getX(), pos2.get().getX());
        int minY = Math.min(pos1.get().getY(), pos2.get().getY());
        int minZ = Math.min(pos1.get().getZ(), pos2.get().getZ());
        int maxX = Math.max(pos1.get().getX(), pos2.get().getX());
        int maxY = Math.max(pos1.get().getY(), pos2.get().getY());
        int maxZ = Math.max(pos1.get().getZ(), pos2.get().getZ());

        BlockPos nearestValid = null;
        double nearestDist = Double.MAX_VALUE;

        for (int y = minY; y <= maxY; y++) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!ru.smole.addon.pathfinder.MovementHelper.isSafeToStandAt(mc.world, pos)) continue;

                    double dist = playerPos.getSquaredDistance(pos);
                    if (dist < nearestDist) {
                        nearestDist = dist;
                        nearestValid = pos;
                    }
                }
            }
        }
        return nearestValid;
    }

    private BlockPos findMiningPosition(BlockPos target) {
        if (mc.world == null || mc.player == null) return null;

        double targetDistance = miningDistance.get();
        double maxRange = range.get() - 0.3;         // range min is 1 -> maxRange >= 0.7 > 0
        double maxRangeSq = maxRange * maxRange;
        BlockPos playerPos = mc.player.getBlockPos();

        BlockPos bestPos = null;
        double bestScore = Double.MAX_VALUE;
        int searchRadius = Math.max((int) Math.ceil(targetDistance) + 2, (int) Math.ceil(maxRange));
        Vec3d targetCenter = Vec3d.ofCenter(target);
        int tx = target.getX(), ty = target.getY(), tz = target.getZ();
        int px = playerPos.getX(), py = playerPos.getY(), pz = playerPos.getZ();

        for (int dx = -searchRadius; dx <= searchRadius; dx++) {
            for (int dz = -searchRadius; dz <= searchRadius; dz++) {
                int hSq = dx * dx + dz * dz;
                if (hSq > maxRangeSq) continue;      // whole column out of reach
                // -4: blocks 3-4 above the feet are minable from below, so
                // stand spots that far down are legal. Every spot must pass
                // the same accessibility rule MINING uses, or we would walk
                // somewhere the block cannot actually be worked from.
                for (int dy = -4; dy <= 2; dy++) {
                    double distSq = hSq + (double) dy * dy;
                    if (distSq > maxRangeSq || distSq < 0.25) continue;
                    double distToTarget = Math.sqrt(distSq);

                    // Score is pure geometry; gate the reachability raycast (and
                    // the accessibility/stand checks) on it beating the incumbent.
                    int ddx = tx + dx - px, ddy = ty + dy - py, ddz = tz + dz - pz;
                    double playerDistSq = (double) ddx * ddx + (double) ddy * ddy + (double) ddz * ddz;
                    double distanceDiff = Math.abs(distToTarget - targetDistance);
                    double score = distanceDiff * 10.0 + Math.sqrt(playerDistSq) * 0.5 + Math.abs(ddy) * 3.0;
                    if (score >= bestScore) continue;

                    BlockPos pos = target.add(dx, dy, dz);
                    if (!isBlockAccessible(pos, target)) continue;
                    if (!ru.smole.addon.pathfinder.MovementHelper.isSafeToStandAt(mc.world, pos)) continue;

                    Vec3d potentialEyePos = new Vec3d(pos.getX() + 0.5, pos.getY() + 1.62, pos.getZ() + 0.5);
                    if (!isBlockReachable(potentialEyePos, targetCenter)) continue;

                    bestScore = score;
                    bestPos = pos;
                    if (distanceDiff < 0.3 && playerDistSq < 4) return bestPos;
                }
            }
        }
        return bestPos;
    }

    // =========================================================================
    // Pure (off-thread) stand-spot search
    //
    // These overloads read the world ONLY through the passed snapshot accessor
    // `a` / `access` and the scalar values captured on the main thread. They
    // touch no mc.* state and mutate no fields, so they are safe to call from the
    // pathfinding worker thread. They must stay side-effect free — in particular
    // they never write standSpotCache/standSpotTarget (applyPathResult does that
    // on the client thread).
    // =========================================================================

    /**
     * Snapshot-based twin of {@link #findMiningPosition(BlockPos)}: the same
     * search box and scoring, but reachability is a single COLLIDER raycast from
     * the candidate eye to the target centre over the immutable snapshot view
     * (see {@link #rayReachesTarget}). {@code range}/{@code miningDistance} are
     * passed in as scalars snapshotted on the main thread.
     */
    private BlockPos findMiningPosition(BlockStateAccessor a, WorldPathAccess access,
                                        BlockPos playerPos, Vec3d eyePos, BlockPos target,
                                        double range, double miningDistance) {
        double targetDistance = miningDistance;
        double maxRange = range - 0.3;               // range min is 1 -> maxRange >= 0.7 > 0
        double maxRangeSq = maxRange * maxRange;

        BlockPos bestPos = null;
        double bestScore = Double.MAX_VALUE;
        int searchRadius = Math.max((int) Math.ceil(targetDistance) + 2, (int) Math.ceil(maxRange));
        Vec3d targetCenter = Vec3d.ofCenter(target);
        int tx = target.getX(), ty = target.getY(), tz = target.getZ();
        int px = playerPos.getX(), py = playerPos.getY(), pz = playerPos.getZ();

        for (int dx = -searchRadius; dx <= searchRadius; dx++) {
            for (int dz = -searchRadius; dz <= searchRadius; dz++) {
                // Whole (dx,dz) column is out of reach when its horizontal offset
                // alone already exceeds maxRange (adding dy only grows distance).
                int hSq = dx * dx + dz * dz;
                if (hSq > maxRangeSq) continue;
                // -4: blocks 3-4 above the feet are minable from below, so stand
                // spots that far down are legal. Every spot must pass the same
                // accessibility rule MINING uses.
                for (int dy = -4; dy <= 2; dy++) {
                    // Squared-distance cull (exact vs the old sqrt compare since
                    // maxRange/0.5 are positive); no sqrt, no BlockPos yet.
                    double distSq = hSq + (double) dy * dy;
                    if (distSq > maxRangeSq || distSq < 0.25) continue;
                    double distToTarget = Math.sqrt(distSq);

                    // The score is pure geometry; the reachability raycast below
                    // is the expensive step. Compute the score first and skip the
                    // whole candidate (raycast + accessibility + stand checks +
                    // the BlockPos allocation) when it cannot beat the incumbent.
                    int ddx = tx + dx - px, ddy = ty + dy - py, ddz = tz + dz - pz;
                    double playerDistSq = (double) ddx * ddx + (double) ddy * ddy + (double) ddz * ddz;
                    double distanceDiff = Math.abs(distToTarget - targetDistance);
                    double score = distanceDiff * 10.0 + Math.sqrt(playerDistSq) * 0.5 + Math.abs(ddy) * 3.0;
                    if (score >= bestScore) continue;

                    BlockPos pos = target.add(dx, dy, dz);
                    if (!isBlockAccessible(pos, target)) continue;
                    if (!access.isSafeToStandAt(pos.getX(), pos.getY(), pos.getZ())) continue;

                    Vec3d potentialEyePos = new Vec3d(pos.getX() + 0.5, pos.getY() + 1.62, pos.getZ() + 0.5);
                    if (!rayReachesTarget(a.view(), potentialEyePos, targetCenter, target, ShapeContext.absent())) continue;

                    bestScore = score;
                    bestPos = pos;
                    if (distanceDiff < 0.3 && playerDistSq < 4) return bestPos;
                }
            }
        }
        return bestPos;
    }

    private BlockPos findNearestSafePosition(WorldPathAccess access, BlockPos playerPos, BlockPos target) {
        BlockPos bestPos = null;
        double bestScore = Double.MAX_VALUE;
        double playerDistToTarget = playerPos.getSquaredDistance(target);
        int px = playerPos.getX(), py = playerPos.getY(), pz = playerPos.getZ();
        int tx = target.getX(), ty = target.getY(), tz = target.getZ();

        for (int dx = -5; dx <= 5; dx++) {
            for (int dz = -5; dz <= 5; dz++) {
                for (int dy = -2; dy <= 2; dy++) {
                    // Cheap arithmetic culls first — only cells nearer the target
                    // than the player, with a winning score, can be selected — so
                    // the ~half that are farther skip isSafeToStandAt entirely and
                    // no BlockPos is allocated for a culled candidate.
                    int ex = px + dx - tx, ey = py + dy - ty, ez = pz + dz - tz;
                    double distToTarget = (double) ex * ex + (double) ey * ey + (double) ez * ez;
                    if (distToTarget >= playerDistToTarget) continue;

                    double distToPlayer = (double) dx * dx + (double) dy * dy + (double) dz * dz;
                    double score = distToTarget + distToPlayer * 0.5;
                    if (score >= bestScore) continue;

                    int wx = px + dx, wy = py + dy, wz = pz + dz;
                    if (!access.isSafeToStandAt(wx, wy, wz)) continue;

                    bestScore = score;
                    bestPos = new BlockPos(wx, wy, wz);
                    if (distToPlayer < 4 && distToTarget < playerDistToTarget * 0.5) return bestPos;
                }
            }
        }
        return bestPos;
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
    private static boolean rayReachesTarget(BlockView view, Vec3d eye, Vec3d point, BlockPos target, ShapeContext ctx) {
        BlockHitResult hit = view.raycast(new RaycastContext(
            eye, point,
            RaycastContext.ShapeType.COLLIDER,
            RaycastContext.FluidHandling.NONE,
            ctx));
        return hit == null || hit.getType() != HitResult.Type.BLOCK || hit.getBlockPos().equals(target);
    }

    // =========================================================================
    // Walk-Target Exclusion
    // =========================================================================

    /**
     * Exclude a failed walk target plus every listed block stacked above it:
     * if the base of a column cannot be worked, the blocks above it cannot be
     * either (a ceiling chimney is unworkable as a whole).
     */
    private void excludeWalkColumn(BlockPos target) {
        walkExclusions.exclude(target.asLong());
        for (BlockPos pos : blocksToMine) {
            if (pos.getX() == target.getX() && pos.getZ() == target.getZ() && pos.getY() > target.getY()) {
                walkExclusions.exclude(pos.asLong());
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
    private void excludeWalkCluster(BlockPos center) {
        walkExclusions.exclude(center.asLong());
        BlockPos.Mutable p = new BlockPos.Mutable();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    p.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    if (blocksToMineSet.contains(p)) walkExclusions.exclude(p.asLong());
                }
            }
        }
        walkTargetTickValid = false;
    }

    /**
     * Abandon the current walk target: exclude its cluster and immediately mine
     * any reachable block instead of bouncing back into walk-target selection
     * (which would re-pick another far cluster and never mine). Falls to IDLE
     * only when nothing is reachable, so normal traversal can resume.
     */
    private void giveUpWalk(BlockPos walkTarget) {
        excludeWalkCluster(walkTarget);
        releaseAllKeys();
        scanBlocks();
        scanTicks = 0;
        if (hasMineableCandidate()) {
            setState(MinerState.MINING);
            tickMining();
        } else {
            setState(MinerState.IDLE);
        }
    }

    /** findMiningPosition is expensive; cache its result per walk target. */
    private BlockPos miningSpotFor(BlockPos target) {
        if (target.equals(standSpotTarget) && standSpotCache != null
            && ru.smole.addon.pathfinder.MovementHelper.isSafeToStandAt(mc.world, standSpotCache)) {
            return standSpotCache;
        }
        standSpotTarget = target;
        standSpotCache = findMiningPosition(target);
        return standSpotCache;
    }

    // =========================================================================
    // Reachability
    // =========================================================================

    private boolean isBlockAccessible(BlockPos playerPos, BlockPos blockPos) {
        int heightDiff = blockPos.getY() - playerPos.getY();
        if (heightDiff <= 2) return true;

        double horizontalDistSq =
            (blockPos.getX() - playerPos.getX()) * (blockPos.getX() - playerPos.getX()) +
            (blockPos.getZ() - playerPos.getZ()) * (blockPos.getZ() - playerPos.getZ());

        return horizontalDistSq <= 4 && heightDiff <= 4;
    }

    // MightyMiner-style selection-cost weights (non-angular part; the sweep adds
    // the angular term with coefficient 1). priority == 1 (no per-block priority).
    private static final float MINING_COEF = 3.0f;
    private static final float DISTANCE_COEF = 0.3f;

    /**
     * Schedule an eased head-turn to {@code pos}: aim at a scattered point on
     * its visible face (nearest by angle), over a randomized, distance-scaled
     * duration with a random easing curve and Bezier bow; ~50% of the time add a
     * second "settle" hop to a farther point at double the duration. Faithful
     * port of MightyMiner's BreakingState.initializeRotation.
     */
    private void scheduleTransition(BlockPos pos) {
        if (mc.player == null || miningRot == null) return;
        Vec3d eyePos = mc.player.getEyePos();

        List<Vec3d> pts = scatteredAimPoints(pos, eyePos);
        Vec3d hop1;
        if (pts.isEmpty()) {
            Vec3d fallback = visibleAimPoint(pos);
            if (fallback == null) return;         // unreachable: leave the head put
            hop1 = fallback;
        } else {
            hop1 = pts.get(0);
        }

        float minP = minPitch.get().floatValue();
        float h1Yaw = getYaw(hop1);
        float h1Pitch = MathHelper.clamp(getPitch(hop1), minP, clampMaxPitch);

        long base = transitionTime.get() + (transitionTimeRandom.get() > 0
            ? rotRandom.nextInt(transitionTimeRandom.get() + 1) : 0);
        double cap = maxTurnSpeed.get();
        float curve = curveAmount.get().floatValue();

        // Every hop starts from rest (EASE_IN_OUT_SINE) so the head ramps up
        // instead of lurching at peak speed on frame one — see buildHop. The
        // randomized duration (transition-time-random) and signed Bezier bow
        // keep the motion human, not uniform.
        miningRot.clear();
        miningRot.queue(EaseRotation.buildHop(serverYaw, serverPitch, h1Yaw, h1Pitch,
            base, cap, (rotRandom.nextBoolean() ? 1f : -1f) * curve));

        // Settle hop: a second drift to a farther point on the same block.
        if (settleDrift.get() && pts.size() >= 2 && rotRandom.nextBoolean()) {
            int half = pts.size() / 2;                                          // >= 1
            Vec3d hop2 = pts.get(half + rotRandom.nextInt(pts.size() - half));  // farther half
            float h2Yaw = getYaw(hop2);
            float h2Pitch = MathHelper.clamp(getPitch(hop2), minP, clampMaxPitch);
            miningRot.queue(EaseRotation.buildHop(h1Yaw, h1Pitch, h2Yaw, h2Pitch,
                base * 2L, cap, (rotRandom.nextBoolean() ? 1f : -1f) * curve));
        }

        miningRot.start(serverYaw, serverPitch, nowMs());
    }

    /**
     * Scattered, eye-visible aim points on {@code pos}'s exposed faces, sorted
     * nearest-angle first from the current look. Reuses the same face-selection
     * and COLLIDER-raycast visibility test as {@link #findVisibleAimPoint}.
     */
    private List<Vec3d> scatteredAimPoints(BlockPos pos, Vec3d eyePos) {
        List<Vec3d> out = new ArrayList<>();
        if (mc.world == null || mc.player == null) return out;

        Vec3d blockCenter = Vec3d.ofCenter(pos);
        for (Direction dir : Direction.values()) {
            Vec3d normal = new Vec3d(dir.getOffsetX(), dir.getOffsetY(), dir.getOffsetZ());
            if (eyePos.subtract(blockCenter).dotProduct(normal) <= 0) continue; // face away
            if (!mc.world.getBlockState(pos.offset(dir)).isAir()) continue;      // occluded
            for (double[] off : FaceScatter.pointsOnFace(
                    dir.getOffsetX(), dir.getOffsetY(), dir.getOffsetZ(), 20, rotRandom)) {
                Vec3d point = new Vec3d(pos.getX() + off[0], pos.getY() + off[1], pos.getZ() + off[2]);
                if (!pitchWithinLimits(eyePos, point)) continue;
                BlockHitResult hit = mc.world.raycast(new RaycastContext(
                    eyePos, point,
                    RaycastContext.ShapeType.COLLIDER,
                    RaycastContext.FluidHandling.NONE,
                    mc.player));
                if (hit == null || hit.getType() != HitResult.Type.BLOCK
                    || hit.getBlockPos().equals(pos)) {
                    out.add(point);
                }
            }
        }
        out.sort(Comparator.comparingDouble(p ->
            SweepAimController.angularDistance(serverYaw, serverPitch, getYaw(p), getPitch(p))));
        return out;
    }

    /**
     * Player-eye aim point for a block, memoized for the current tick. The
     * world and the eye position are constant within a tick, so the (up to
     * 5-raycast) findVisibleAimPoint result is identical no matter which helper
     * asks first — this collapses the 2-4 duplicate reachability passes per
     * tick (findBestReachableBlock, hasLocalMass, collectAimCandidates,
     * findNextTarget) down to one raycast per block.
     */
    private Vec3d visibleAimPoint(BlockPos pos) {
        if (mc.player == null || mc.world == null) return null;
        long key = pos.asLong();
        Vec3d cached = aimPointMemo.get(key);
        if (cached != null) return cached == AIM_MISS ? null : cached;
        Vec3d result = findVisibleAimPoint(mc.player.getEyePos(), pos);
        aimPointMemo.put(key, result == null ? AIM_MISS : result);
        return result;
    }

    /** Player-eye reachability, memoized for the current tick. */
    private boolean reachableFromEye(BlockPos pos) {
        return visibleAimPoint(pos) != null;
    }

    /**
     * Eye-independent per-block facts, memoized for the current tick: block
     * state, hardness, tool break delta/ticks and accessibility. The four
     * MINING target-selection passes (collectAimCandidates,
     * findBestReachableBlock, hasLocalMass, findNextTarget) each recomputed
     * these separately; the world is constant within a tick, so each block's
     * facts are computed once here and shared. Deliberately does not include
     * the aim point / eye reachability (see {@link #visibleAimPoint}) — those
     * stay on their own memo since they are consulted by callers that must
     * not be gated on breakDelta > 0 (e.g. the mine-vs-walk decision).
     */
    private BlockEval evalAt(BlockPos playerPos, BlockPos pos) {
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

    private boolean isBlockReachable(Vec3d eyePos, Vec3d blockCenter) {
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
    private Vec3d findVisibleAimPoint(Vec3d eyePos, BlockPos pos) {
        if (mc.world == null || mc.player == null) return null;

        Vec3d blockCenter = Vec3d.ofCenter(pos);
        double dx = blockCenter.x - eyePos.x;
        double dy = blockCenter.y - eyePos.y;
        double dz = blockCenter.z - eyePos.z;
        double horizontalDist = Math.sqrt(dx * dx + dz * dz);

        if (dy > 0.5 && horizontalDist < 0.3) return null;
        if (dy < -4.0 && horizontalDist < 0.3) return null;

        // Aim points sit 0.05 inside the face so the raycast unambiguously
        // enters the block instead of grazing a shared face plane.
        List<Vec3d> points = new ArrayList<>(5);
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

    private boolean pitchWithinLimits(Vec3d eyePos, Vec3d point) {
        double dx = point.x - eyePos.x;
        double dy = point.y - eyePos.y;
        double dz = point.z - eyePos.z;
        double horizDist = Math.sqrt(dx * dx + dz * dz);
        float requiredPitch = (float) -Math.toDegrees(Math.atan2(dy, horizDist));
        // Digging straight down in your own column is a normal mining move
        // (layer mining depends on it), but it needs pitch ~88-90 which any
        // sane max-pitch cuts off — exempt it instead of wedging on the block
        // underfoot forever.
        boolean ownColumnDig = requiredPitch > 0 && horizDist < 0.8;
        return (requiredPitch <= maxPitch.get().floatValue() || ownColumnDig)
            && requiredPitch >= minPitch.get().floatValue();
    }

    private BlockPos getCrosshairBlock() {
        if (mc.player == null || mc.world == null) return null;

        Vec3d eyePos = mc.player.getEyePos();
        Vec3d lookVec = getVectorForRotation(serverPitch, serverYaw);
        Vec3d endPos = eyePos.add(lookVec.multiply(range.get()));

        BlockHitResult hitResult = mc.world.raycast(new RaycastContext(
            eyePos, endPos,
            RaycastContext.ShapeType.COLLIDER,
            RaycastContext.FluidHandling.NONE,
            mc.player
        ));

        return hitResult.getType() == HitResult.Type.BLOCK ? hitResult.getBlockPos() : null;
    }

    // =========================================================================
    // Math Helpers
    // =========================================================================

    private float getYaw(Vec3d pos) {
        if (mc.player == null) return 0f;
        double diffX = pos.x - mc.player.getX();
        double diffZ = pos.z - mc.player.getZ();
        return (float) Math.toDegrees(Math.atan2(diffZ, diffX)) - 90f;
    }

    private float getPitch(Vec3d pos) {
        if (mc.player == null) return 0f;
        double diffX = pos.x - mc.player.getX();
        double diffY = pos.y - mc.player.getEyeY();
        double diffZ = pos.z - mc.player.getZ();
        double diffXZ = Math.sqrt(diffX * diffX + diffZ * diffZ);
        return (float) -Math.toDegrees(Math.atan2(diffY, diffXZ));
    }

    private Vec3d getVectorForRotation(float pitch, float yaw) {
        float yawRad = (float) Math.toRadians(yaw);
        float pitchRad = (float) Math.toRadians(pitch);
        float cosYaw = MathHelper.cos(-yawRad - (float) Math.PI);
        float sinYaw = MathHelper.sin(-yawRad - (float) Math.PI);
        float cosPitch = -MathHelper.cos(-pitchRad);
        float sinPitch = MathHelper.sin(-pitchRad);
        return new Vec3d(sinYaw * cosPitch, sinPitch, cosYaw * cosPitch);
    }

    private boolean isHoldingPickaxe() {
        if (mc.player == null) return false;
        String itemName = mc.player.getMainHandStack().getItem().getName().getString().toLowerCase();
        return itemName.contains("pickaxe");
    }

    private boolean isPlayerMoving() {
        if (mc.options == null) return false;
        return mc.options.forwardKey.isPressed() || mc.options.backKey.isPressed()
            || mc.options.leftKey.isPressed() || mc.options.rightKey.isPressed();
    }

    private void releaseAllKeys() {
        if (mc.options == null) return;
        mc.options.jumpKey.setPressed(false);
        mc.options.sneakKey.setPressed(false);
        mc.options.forwardKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
        mc.options.sprintKey.setPressed(false);
        mc.options.attackKey.setPressed(false);
    }

    // =========================================================================
    // Render
    // =========================================================================

    @EventHandler
    private void onRender(Render3DEvent event) {
        applyRotationFrame();

        if (!render.get()) return;

        // Current target
        if (renderCurrentTarget.get() && targetBlock != null) {
            event.renderer.box(targetBlock, currentTargetSideColor.get(), currentTargetLineColor.get(), shapeMode.get(), 0);
        }

        // Next target
        if (renderNextTarget.get() && nextTarget != null && !nextTarget.equals(targetBlock)) {
            event.renderer.box(nextTarget, nextTargetSideColor.get(), nextTargetLineColor.get(), shapeMode.get(), 0);
            if (targetBlock != null) {
                event.renderer.line(
                    targetBlock.getX() + 0.5, targetBlock.getY() + 0.5, targetBlock.getZ() + 0.5,
                    nextTarget.getX() + 0.5, nextTarget.getY() + 0.5, nextTarget.getZ() + 0.5,
                    nextTargetLineColor.get()
                );
            }
        }

        // All blocks to mine
        if (renderBlocksToMine.get()) {
            SettingColor fadedSide = new SettingColor(sideColor.get().r, sideColor.get().g, sideColor.get().b, 40);
            SettingColor fadedLine = new SettingColor(lineColor.get().r, lineColor.get().g, lineColor.get().b, 150);
            for (BlockPos pos : blocksToMine) {
                if (pos.equals(targetBlock) || pos.equals(nextTarget)) continue;
                event.renderer.box(pos, fadedSide, fadedLine, shapeMode.get(), 0);
            }
        }

        // Mining area
        if (useArea.get() && renderArea.get()) {
            int minX = Math.min(pos1.get().getX(), pos2.get().getX());
            int minY = Math.min(pos1.get().getY(), pos2.get().getY());
            int minZ = Math.min(pos1.get().getZ(), pos2.get().getZ());
            int maxX = Math.max(pos1.get().getX(), pos2.get().getX()) + 1;
            int maxY = Math.max(pos1.get().getY(), pos2.get().getY()) + 1;
            int maxZ = Math.max(pos1.get().getZ(), pos2.get().getZ()) + 1;

            event.renderer.box(minX, minY, minZ, maxX, maxY, maxZ,
                areaSideColor.get(), areaLineColor.get(), shapeMode.get(), 0);

            if (layerMining.get()) {
                int[] layerBounds = getCurrentLayerBounds();
                if (layerBounds != null) {
                    SettingColor layerSide = new SettingColor(0, 255, 0, 30);
                    SettingColor layerLine = new SettingColor(0, 255, 0, 150);
                    event.renderer.box(minX, layerBounds[0], minZ, maxX, layerBounds[1] + 1, maxZ,
                        layerSide, layerLine, ShapeMode.Both, 0);
                }
            }
        }

        // Pathfinder path
        if (usePathfinder.get() && renderPath.get() && pathExecutor != null && pathExecutor.isActive()) {
            List<BlockPos> pathToRender = pathExecutor.getRemainingPath();
            if (pathToRender != null && !pathToRender.isEmpty()) {
                SettingColor pathSide = new SettingColor(pathColor.get().r, pathColor.get().g, pathColor.get().b, 30);
                for (int i = 0; i < pathToRender.size(); i++) {
                    BlockPos pos = pathToRender.get(i);
                    double renderY = pos.getY();

                    event.renderer.box(
                        pos.getX() + 0.25, renderY, pos.getZ() + 0.25,
                        pos.getX() + 0.75, renderY + 0.05, pos.getZ() + 0.75,
                        pathSide, pathColor.get(), ShapeMode.Both, 0
                    );

                    if (i < pathToRender.size() - 1) {
                        BlockPos next = pathToRender.get(i + 1);
                        event.renderer.line(
                            pos.getX() + 0.5, renderY + 0.05, pos.getZ() + 0.5,
                            next.getX() + 0.5, next.getY() + 0.05, next.getZ() + 0.5,
                            pathColor.get()
                        );
                    }
                }
            }
        }
    }
}
