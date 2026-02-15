package ru.smole.addon.feature;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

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
import net.minecraft.client.option.KeyBinding;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.feature.superminer.ListMode;
import ru.smole.addon.feature.superminer.MineMode;
import ru.smole.addon.feature.superminer.pattern.PatternType;
import ru.smole.addon.feature.superminer.pattern.RotationPattern;
import ru.smole.addon.mixin.IKeyBindingAccessor;
import ru.smole.addon.pathfinder.AStarPathfinder;
import ru.smole.addon.pathfinder.PathExecutor;

public class SuperMiner extends Module {

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgArea = settings.createGroup("Mining Area");
    private final SettingGroup sgRotation = settings.createGroup("Rotation");
    private final SettingGroup sgPathfinder = settings.createGroup("Pathfinder");
    private final SettingGroup sgFilter = settings.createGroup("Block Filter");
    private final SettingGroup sgRender = settings.createGroup("Render");

    // General settings
    private final Setting<MineMode> mineMode = sgGeneral.add(new EnumSetting.Builder<MineMode>()
            .name("mine-mode")
            .description("Hold = simulate holding LMB. Click = simulate clicking LMB.")
            .defaultValue(MineMode.Hold)
            .build()
    );

    private final Setting<Double> range = sgGeneral.add(new DoubleSetting.Builder()
            .name("range")
            .description("Maximum range to mine blocks.")
            .defaultValue(4.5)
            .min(1)
            .max(6)
            .sliderRange(1, 6)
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
            .min(0.5)
            .max(10.0)
            .sliderRange(0.5, 10.0)
            .visible(() -> mineMode.get() == MineMode.Hold && holdReset.get())
            .build()
    );


    // Area settings
    private final Setting<BlockPos> pos1 = sgArea.add(new BlockPosSetting.Builder()
            .name("pos-1")
            .description("First corner of the mining area.")
            .defaultValue(BlockPos.ORIGIN)
            .build()
    );

    private final Setting<BlockPos> pos2 = sgArea.add(new BlockPosSetting.Builder()
            .name("pos-2")
            .description("Second corner of the mining area.")
            .defaultValue(BlockPos.ORIGIN)
            .build()
    );

    private final Setting<Boolean> useArea = sgArea.add(new BoolSetting.Builder()
            .name("use-area")
            .description("Only mine blocks within the defined area.")
            .defaultValue(false)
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
            .min(1)
            .max(5)
            .sliderRange(1, 5)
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

    // Rotation settings
    private final Setting<Boolean> rotate = sgRotation.add(new BoolSetting.Builder()
            .name("rotate")
            .description("Rotate towards blocks (server-side).")
            .defaultValue(true)
            .build()
    );

    private final Setting<PatternType> rotationPattern = sgRotation.add(new EnumSetting.Builder<PatternType>()
            .name("rotation-pattern")
            .description("Pattern of head movement. Ellipse = smooth sweeping motion like real player.")
            .defaultValue(PatternType.Ellipse)
            .visible(rotate::get)
            .build()
    );

    private final Setting<Double> patternWidth = sgRotation.add(new DoubleSetting.Builder()
            .name("pattern-width")
            .description("Width of rotation pattern. Yaw will oscillate ±(width/2) degrees from center.")
            .defaultValue(30.0)
            .min(5)
            .max(90)
            .sliderRange(5, 90)
            .visible(() -> rotate.get() && rotationPattern.get() != PatternType.Direct)
            .build()
    );

    private final Setting<Double> patternHeight = sgRotation.add(new DoubleSetting.Builder()
            .name("pattern-height")
            .description("Height of rotation pattern. Pitch will oscillate ±(height/2) degrees from center.")
            .defaultValue(15.0)
            .min(5)
            .max(45)
            .sliderRange(5, 45)
            .visible(() -> rotate.get() && rotationPattern.get() != PatternType.Direct)
            .build()
    );

    private final Setting<Double> patternSpeed = sgRotation.add(new DoubleSetting.Builder()
            .name("pattern-speed")
            .description("Speed of the rotation pattern movement (degrees per tick).")
            .defaultValue(25.0)
            .min(1)
            .max(90)
            .sliderRange(1, 90)
            .visible(() -> rotate.get() && rotationPattern.get() != PatternType.Direct)
            .build()
    );

    private final Setting<Double> rotationSpeed = sgRotation.add(new DoubleSetting.Builder()
            .name("rotation-speed")
            .description("How fast to rotate towards target (degrees per tick). Lower = safer for anticheat.")
            .defaultValue(25.0)
            .min(5)
            .max(180)
            .sliderRange(5, 180)
            .visible(() -> rotate.get() && rotationPattern.get() == PatternType.Direct)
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
            .min(-90)
            .max(0)
            .sliderRange(-90, 0)
            .visible(rotate::get)
            .build()
    );

    private final Setting<Double> maxPitch = sgRotation.add(new DoubleSetting.Builder()
            .name("max-pitch")
            .description("Maximum pitch (looking down). Positive = looking down. 90 = straight down.")
            .defaultValue(85.0)
            .min(0)
            .max(90)
            .sliderRange(0, 90)
            .visible(rotate::get)
            .build()
    );

    // Pathfinder settings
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
            .min(500)
            .max(50000)
            .sliderRange(500, 20000)
            .visible(usePathfinder::get)
            .build()
    );

    private final Setting<Integer> maxFallHeight = sgPathfinder.add(new IntSetting.Builder()
            .name("max-fall-height")
            .description("Maximum blocks to fall during pathfinding.")
            .defaultValue(3)
            .min(1)
            .max(10)
            .sliderRange(1, 10)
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
            .visible(() -> usePathfinder.get() && useArea.get())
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
            .min(5)
            .max(100)
            .sliderRange(5, 100)
            .visible(() -> usePathfinder.get() && useArea.get() && returnToArea.get())
            .build()
    );

    private final Setting<Double> miningDistance = sgPathfinder.add(new DoubleSetting.Builder()
            .name("mining-distance")
            .description("Target distance to blocks when pathfinding (closer = more thorough mining).")
            .defaultValue(2.5)
            .min(1.0)
            .max(5.0)
            .sliderRange(1.0, 5.0)
            .visible(usePathfinder::get)
            .build()
    );

    private final Setting<Integer> minBlocksToMove = sgPathfinder.add(new IntSetting.Builder()
            .name("min-blocks-to-move")
            .description("Minimum percentage of blocks that must be mined before moving to next area (0-100%).")
            .defaultValue(80)
            .min(0)
            .max(100)
            .sliderRange(0, 100)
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

    // Block Filter settings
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

    // Render settings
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

    // State
    private BlockPos currentTarget;
    private BlockPos nextMineTarget; // Next block to walk to when no reachable blocks
    private BlockPos stickyTarget; // Sticky target - don't switch until block is broken or unreachable
    private int stickyTargetTicks = 0; // How long we've been targeting the same block
    private static final int MAX_STICKY_TICKS = 100; // 5 seconds max on same block
    private BlockPos currentlyBreakingBlock = null; // Block currently being broken by Minecraft
    private int breakingBlockTicks = 0; // How long we've been breaking the current block
    private float serverYaw;
    private float serverPitch;
    private float baseYaw;      // Base yaw for pattern rotation
    private float basePitch;    // Base pitch for pattern rotation
    private double patternAngle; // Current angle in the rotation pattern (0-360)
    private boolean attackKeyPressed; // Track if we're holding attack key
    private float lastMiningYaw;   // Last yaw while mining (for restore)
    private float lastMiningPitch; // Last pitch while mining (for restore)
    private final List<BlockPos> blocksToMine = new ArrayList<>();

    // Hold reset state
    private int holdResetTimer = 0; // Ticks since last hold reset
    private boolean isInResetPause = false; // True during the brief pause between release and re-press
    private int resetPauseTicks = 0; // Counter for pause duration

    // Pathfinder state
    private AStarPathfinder pathfinder;
    private PathExecutor pathExecutor;
    private boolean needsPathRecalculation = true;
    private BlockPos lastPathTarget;
    private boolean isReturningToArea = false; // Track if we're returning to mining area
    private BlockPos returnTarget = null; // Target position inside the area
    private int pathRecalcCooldown = 0; // Cooldown to prevent constant recalculation
    private int failedPathAttempts = 0; // Counter for failed A* calculations
    private static final int MAX_FAILED_PATH_ATTEMPTS = 3; // Stop after 3 failures
    private int initialBlocksInRange = 0; // Initial count of blocks when arrived at position

    // Layer mining state
    private int currentLayerIndex = 0; // Current layer being mined (0 = first layer)
    private int layerStuckCounter = 0; // Counter for detecting stuck on layer
    private static final int LAYER_STUCK_THRESHOLD = 60; // Ticks before considering layer complete

    public SuperMiner() {
        super(SmoleAddon.CATEGORY, "super-miner", "Mines blocks with realistic head movement pattern like a real player.");
    }


    @Override
    public String getInfoString() {
        if (useArea.get() && layerMining.get()) {
            int minY = Math.min(pos1.get().getY(), pos2.get().getY());
            int maxY = Math.max(pos1.get().getY(), pos2.get().getY());
            int totalHeight = maxY - minY + 1;
            int lHeight = layerHeight.get();
            int totalLayers = (int) Math.ceil((double) totalHeight / lHeight);
            return "L" + (currentLayerIndex + 1) + "/" + totalLayers + " [" + blocksToMine.size() + "]";
        }
        return String.valueOf(blocksToMine.size());
    }

    @Override
    public void onActivate() {
        currentTarget = null;
        nextMineTarget = null;
        patternAngle = 0;
        attackKeyPressed = false;
        blocksToMine.clear();

        // Reset hold timer
        holdResetTimer = 0;
        isInResetPause = false;
        resetPauseTicks = 0;
        stickyTarget = null;
        stickyTargetTicks = 0;
        currentlyBreakingBlock = null;
        breakingBlockTicks = 0;

        // Initialize pathfinder
        pathfinder = new AStarPathfinder(
                pathfindMaxIterations.get(),
                maxFallHeight.get(),
                true, // allowDiagonal
                allowJump.get()
        );
        pathExecutor = new PathExecutor();
        pathExecutor.setAllowSprint(allowSprint.get());
        pathExecutor.setAllowJump(allowJump.get());
        needsPathRecalculation = true;
        lastPathTarget = null;
        isReturningToArea = false;
        returnTarget = null;
        pathRecalcCooldown = 0;
        failedPathAttempts = 0;
        initialBlocksInRange = 0;
        currentLayerIndex = 0;
        layerStuckCounter = 0;
        stickyTarget = null; // Reset sticky target

        if (mc.player != null) {
            serverYaw = mc.player.getYaw();
            serverPitch = mc.player.getPitch();
            baseYaw = serverYaw;
            basePitch = Math.max(-45, Math.min(45, serverPitch)); // Keep pitch reasonable
            lastMiningYaw = serverYaw;
            lastMiningPitch = serverPitch;
        }
    }

    @Override
    public void onDeactivate() {
        blocksToMine.clear();
        currentTarget = null;
        nextMineTarget = null;
        stickyTarget = null; // Reset sticky target

        // Release attack key if we were holding it
        if (attackKeyPressed) {
            setAttackKeyPressed(false);
            attackKeyPressed = false;
        }

        // Restore rotation to last mining position
        if (restoreRotation.get() && rotate.get() && mc.player != null) {
            // Set player rotation directly so it takes effect
            mc.player.setYaw(lastMiningYaw);
            mc.player.setPitch(lastMiningPitch);
        }

        // Stop pathfinder
        if (pathfinder != null) {
            pathfinder.stop();
        }
        if (pathExecutor != null) {
            pathExecutor.stop();
            pathExecutor.releaseAllKeys();
        }


        // Always release all movement keys
        if (mc.options != null) {
            mc.options.jumpKey.setPressed(false);
            mc.options.sneakKey.setPressed(false);
            mc.options.forwardKey.setPressed(false);
            mc.options.backKey.setPressed(false);
            mc.options.leftKey.setPressed(false);
            mc.options.rightKey.setPressed(false);
            mc.options.sprintKey.setPressed(false);
        }
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.world == null) return;
        if (mc.player.getAbilities().creativeMode) return;
        if (onlyPickaxe.get() && !isHoldingPickaxe()) return;

        // Update blocks to mine list FIRST (needed for handleReturnToArea check)
        updateBlocksToMine();

        // Handle layer mining - switch to next layer if current is empty or stuck
        if (useArea.get() && layerMining.get()) {
            // First, check if player is far from current layer and recalculate
            recalculateLayerIfNeeded();

            if (blocksToMine.isEmpty()) {
                // Current layer is empty, try next layer
                if (tryNextLayer()) {
                    updateBlocksToMine(); // Refresh block list for new layer
                }
            } else {
                // Check if we're making progress
                boolean hasReachableBlock = hasAnyReachableBlock();
                if (!hasReachableBlock) {
                    layerStuckCounter++;
                    if (layerStuckCounter >= LAYER_STUCK_THRESHOLD) {
                        // Stuck on this layer, try next
                        if (tryNextLayer()) {
                            updateBlocksToMine();
                            layerStuckCounter = 0;
                        }
                    }
                } else {
                    layerStuckCounter = 0; // Reset counter if making progress
                }
            }
        }

        // If no blocks to mine, stop mining and pathfinding
        if (blocksToMine.isEmpty()) {
            currentTarget = null;
            if (attackKeyPressed) {
                setAttackKeyPressed(false);
                attackKeyPressed = false;
            }
            if (pathExecutor != null) {
                pathExecutor.releaseAllKeys();
            }
            return;
        }

        // Check if player is outside mining area and needs to return
        if (useArea.get() && returnToArea.get() && usePathfinder.get()) {
            if (handleReturnToArea()) {
                // Currently returning to area, don't do normal mining
                return;
            }
        }

        // Handle pathfinding if enabled
        if (usePathfinder.get()) {
            handlePathfinding();
        } else if (!useArea.get()) {
            // When not using area and not using pathfinder, still walk to blocks if none are reachable
            handleSimpleWalkToBlocks();
        }

        // Check if player is actively moving (pathfinding, simple walk, or manual)
        boolean isMoving = (pathExecutor != null && pathExecutor.isActive())
                || mc.options.forwardKey.isPressed();

        // Update rotation pattern
        if (rotate.get()) {
            updateRotation();

            // Both Hold and Click modes now use keybinds, so we need the CLIENT
            // to actually look at the block because Minecraft uses client rotation
            // to determine what block to mine/attack
            mc.player.setYaw(serverYaw);
            mc.player.setPitch(serverPitch);

            // Save last rotation for restore on deactivate
            if (currentTarget != null || !blocksToMine.isEmpty()) {
                lastMiningYaw = serverYaw;
                lastMiningPitch = serverPitch;
            }
        }

        // Get the block we're actually looking at with current rotation
        BlockPos lookingAt = getBlockLookingAt();

        // If pause mining while moving is enabled and we're moving, don't mine
        if (pauseMiningWhileMoving.get() && isMoving) {
            if (attackKeyPressed) {
                setAttackKeyPressed(false);
                attackKeyPressed = false;
            }
            currentTarget = null;
            return;
        }

        if (mineMode.get() == MineMode.Hold) {
            // Hold mode - continuously mine whatever we're looking at
            mineBlockHold(lookingAt);
        } else {
            // Click mode - only mine target blocks from the list
            if (lookingAt != null && blocksToMine.contains(lookingAt)) {
                mineBlockClick(lookingAt);
            }
        }

        // Update current target for rendering - show the block we're ACTUALLY mining
        // Priority: currentlyBreakingBlock > lookingAt (if valid) > stickyTarget
        if (currentlyBreakingBlock != null && mc.world != null) {
            BlockState state = mc.world.getBlockState(currentlyBreakingBlock);
            if (!state.isAir()) {
                currentTarget = currentlyBreakingBlock;
            } else {
                currentTarget = stickyTarget;
            }
        } else if (lookingAt != null && blocksToMine.contains(lookingAt)) {
            currentTarget = lookingAt;
        } else {
            currentTarget = stickyTarget;
        }
    }

    /**
     * Handle pathfinding logic
     */
    private void handlePathfinding() {
        if (mc.player == null || blocksToMine.isEmpty()) {
            return;
        }

        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        double rangeSq = range.get() * range.get();
        double miningDistSq = miningDistance.get() * miningDistance.get();

        // Find nearest block and check if we have blocks to mine
        // When allowJump is disabled, prefer blocks that don't require jumping
        BlockPos nearestBlock = null;
        double nearestDistSq = Double.MAX_VALUE;
        BlockPos nearestNoJumpBlock = null;  // Best block that doesn't require jump
        double nearestNoJumpDistSq = Double.MAX_VALUE;
        boolean hasBlockWithinMiningDistance = false;
        int blocksWithinMiningDist = 0;

        for (BlockPos block : blocksToMine) {
            Vec3d blockCenter = Vec3d.ofCenter(block);
            double distSq = eyePos.squaredDistanceTo(blockCenter);
            int heightDiff = block.getY() - playerPos.getY();
            boolean requiresJump = heightDiff > 0;

            // Track nearest block (regardless of range - for pathfinding target)
            if (distSq < nearestDistSq) {
                nearestDistSq = distSq;
                nearestBlock = block;
            }

            // Track nearest block that doesn't require jumping
            if (!requiresJump && distSq < nearestNoJumpDistSq) {
                nearestNoJumpDistSq = distSq;
                nearestNoJumpBlock = block;
            }

            // Check if block is within mining distance AND reachable
            if (distSq <= miningDistSq && distSq <= rangeSq && isBlockReachable(eyePos, blockCenter)) {
                hasBlockWithinMiningDistance = true;
                blocksWithinMiningDist++;
            }
        }

        // If no blocks found at all, nothing to do
        if (nearestBlock == null) return;

        // When allowJump is disabled, prefer blocks that don't require jumping
        // But only if they're not too much farther (within 3x distance)
        if (!allowJump.get() && nearestNoJumpBlock != null) {
            if (nearestNoJumpDistSq <= nearestDistSq * 9.0) {  // 3x distance = 9x squared distance
                nearestBlock = nearestNoJumpBlock;
                nearestDistSq = nearestNoJumpDistSq;
            }
        }

        // If we have reachable blocks within mining distance, mine them - don't pathfind
        if (hasBlockWithinMiningDistance && blocksWithinMiningDist > 0) {
            // Track blocks for minBlocksToMove
            if (initialBlocksInRange == 0) {
                initialBlocksInRange = blocksWithinMiningDist;
            }

            // Check if we've mined enough blocks
            double remainingPercent = (blocksWithinMiningDist * 100.0) / Math.max(initialBlocksInRange, 1);
            double thresholdPercent = 100.0 - minBlocksToMove.get();

            if (remainingPercent > thresholdPercent) {
                // Still mining - stop pathfinding
                if (pathExecutor != null && pathExecutor.isActive()) {
                    pathExecutor.stop();
                    pathExecutor.releaseAllKeys();
                }
                return;
            }

            // Mined enough, reset and continue to pathfind
            initialBlocksInRange = 0;
        } else {
            // No blocks within mining distance - reset counter and force pathfinding
            initialBlocksInRange = 0;
        }

        // No blocks within mining distance - MUST pathfind to nearest block!

        // Cooldown to prevent spam
        if (pathRecalcCooldown > 0) {
            pathRecalcCooldown--;
            if (autoWalk.get() && pathExecutor != null && pathExecutor.isActive()) {
                PathExecutor.MovementInput input = pathExecutor.tick();
                applyMovementWithSneak(input, input.jump);
            }
            return;
        }

        // Use simple movement if pathfinding failed too many times
        if (failedPathAttempts >= MAX_FAILED_PATH_ATTEMPTS) {
            if (autoWalk.get()) {
                trySimpleMovementNoJump(nearestBlock);
            }
            pathRecalcCooldown = 20; // 1 second (was 40)
            failedPathAttempts = 0;
            return;
        }

        // Check if target changed
        boolean targetChanged = lastPathTarget == null || !lastPathTarget.equals(nearestBlock);
        if (targetChanged) {
            failedPathAttempts = 0;
        }

        // Recalculate if needed
        boolean needsRecalc = targetChanged || (pathExecutor == null || !pathExecutor.isActive());

        // Check if stuck
        if (pathExecutor != null && pathExecutor.isActive() && pathExecutor.isStuck()) {
            pathExecutor.stop();
            pathExecutor.releaseAllKeys();
            failedPathAttempts++;
            pathRecalcCooldown = 10; // 0.5 second (was 20)
            return;
        }

        if (needsRecalc) {
            calculateNewPath(nearestBlock);
        }

        // Execute path
        if (autoWalk.get() && pathExecutor != null && pathExecutor.isActive()) {
            PathExecutor.MovementInput input = pathExecutor.tick();
            applyMovementWithSneak(input, input.jump);
        }
    }

    /**
     * Apply movement input with sneak support
     * Sneak is held during mining, released when jumping
     * IMPORTANT: Jumps are disabled to prevent jump-mine-fail loop
     */
    private void applyMovementWithSneak(PathExecutor.MovementInput input, boolean needsJump) {
        if (mc.player == null || mc.options == null) return;

        // Apply movement from pathfinder but BLOCK jumps when allowJump is disabled
        // This prevents the jump-mine-fail loop where player jumps and tries to mine mid-air
        PathExecutor.MovementInput noJumpInput = new PathExecutor.MovementInput();
        noJumpInput.forward = input.forward;
        noJumpInput.backward = input.backward;
        noJumpInput.strafe = input.strafe;
        noJumpInput.jump = allowJump.get() ? input.jump : false;  // Only allow jump if setting enabled
        noJumpInput.sprint = input.sprint;

        pathExecutor.applyMovement(noJumpInput);

        // Handle sneak - always sneak when mining
        if (useSneak.get()) {
            mc.options.sneakKey.setPressed(true);
        }
    }

    /**
     * Simple movement when pathfinder fails - just walk towards target and jump if needed
     */
    private void trySimpleMovement(BlockPos target) {
        if (mc.player == null || mc.world == null) return;

        BlockPos playerPos = mc.player.getBlockPos();

        // Check if target is too high to reach by walking
        int heightDiff = target.getY() - playerPos.getY();
        if (heightDiff > 1) {
            // Target is 2+ blocks above us - can't jump there
            // Stop trying to walk to it
            mc.options.forwardKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
            mc.options.sprintKey.setPressed(false);
            return;
        }

        double dx = target.getX() + 0.5 - mc.player.getX();
        double dz = target.getZ() + 0.5 - mc.player.getZ();
        double horizontalDist = Math.sqrt(dx * dx + dz * dz);

        // If we're very close to target, don't move
        if (horizontalDist < 1.5) {
            mc.options.forwardKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
            return;
        }

        // Calculate target yaw to look at target block
        float targetYaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
        float currentYaw = mc.player.getYaw();

        // Calculate yaw difference
        float yawDiff = targetYaw - currentYaw;
        while (yawDiff > 180) yawDiff -= 360;
        while (yawDiff < -180) yawDiff += 360;

        // Smoothly rotate player towards target
        float turnSpeed = 15.0f; // degrees per tick
        if (Math.abs(yawDiff) > turnSpeed) {
            float newYaw = currentYaw + Math.signum(yawDiff) * turnSpeed;
            mc.player.setYaw(newYaw);
        } else {
            mc.player.setYaw(targetYaw);
        }

        // If not facing the right direction (> 60 degrees off), just turn, don't walk
        if (Math.abs(yawDiff) > 60) {
            mc.options.forwardKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
            return;
        }

        BlockPos inFront = playerPos.offset(mc.player.getHorizontalFacing());
        BlockPos inFrontUp = inFront.up();
        BlockPos inFrontUp2 = inFront.up(2);
        BlockPos belowInFront = inFront.down();

        // Check block states
        BlockState frontState = mc.world.getBlockState(inFront);
        BlockState frontUpState = mc.world.getBlockState(inFrontUp);

        // Is there a solid block at feet level in front?
        boolean blockInFront = !frontState.isAir() && frontState.isSolidBlock(mc.world, inFront);

        // If blocked, try to go around by strafing (NEVER jump)
        if (blockInFront || mc.player.horizontalCollision) {
            mc.options.forwardKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
            mc.options.sprintKey.setPressed(false);

            // Try to strafe around the obstacle
            BlockPos leftPos = playerPos.offset(mc.player.getHorizontalFacing().rotateYCounterclockwise());
            BlockPos rightPos = playerPos.offset(mc.player.getHorizontalFacing().rotateYClockwise());

            boolean leftOpen = mc.world.getBlockState(leftPos).isAir() &&
                              mc.world.getBlockState(leftPos.up()).isAir();
            boolean rightOpen = mc.world.getBlockState(rightPos).isAir() &&
                               mc.world.getBlockState(rightPos.up()).isAir();

            if (leftOpen && !rightOpen) {
                mc.options.leftKey.setPressed(true);
                mc.options.rightKey.setPressed(false);
            } else if (rightOpen && !leftOpen) {
                mc.options.leftKey.setPressed(false);
                mc.options.rightKey.setPressed(true);
            } else if (leftOpen && rightOpen) {
                // Both open - pick one (alternate based on time)
                boolean goLeft = (System.currentTimeMillis() / 500) % 2 == 0;
                mc.options.leftKey.setPressed(goLeft);
                mc.options.rightKey.setPressed(!goLeft);
            } else {
                // Both blocked - back up
                mc.options.backKey.setPressed(true);
                mc.options.leftKey.setPressed(false);
                mc.options.rightKey.setPressed(false);
            }
            return;
        }
        // Clear strafe keys when moving forward normally
        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
        mc.options.backKey.setPressed(false);

        // Walk forward towards target
        mc.options.forwardKey.setPressed(true);

        // Enable sprint if allowed
        if (allowSprint.get()) {
            mc.options.sprintKey.setPressed(true);
        }

        // NEVER jump when mining - it causes jump-mine-fail loop
        // If we need to jump, we should find another path instead
        mc.options.jumpKey.setPressed(false);

        // Handle sneak - always sneak since we're not jumping
        if (useSneak.get()) {
            mc.options.sneakKey.setPressed(true);
        }
    }

    /**
     * Simple movement WITHOUT jumping - just walk towards target.
     * Used when we want to reach blocks without the jump-mine-fail loop.
     * If path is blocked, tries to go around but never jumps.
     */
    private void trySimpleMovementNoJump(BlockPos target) {
        if (mc.player == null || mc.world == null) return;

        BlockPos playerPos = mc.player.getBlockPos();

        double dx = target.getX() + 0.5 - mc.player.getX();
        double dz = target.getZ() + 0.5 - mc.player.getZ();
        double horizontalDist = Math.sqrt(dx * dx + dz * dz);

        // Never jump
        mc.options.jumpKey.setPressed(false);

        // If we're very close to target, don't move
        if (horizontalDist < 1.5) {
            mc.options.forwardKey.setPressed(false);
            mc.options.sprintKey.setPressed(false);
            return;
        }

        // Calculate target yaw to look at target block
        float targetYaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
        float currentYaw = mc.player.getYaw();

        // Calculate yaw difference
        float yawDiff = targetYaw - currentYaw;
        while (yawDiff > 180) yawDiff -= 360;
        while (yawDiff < -180) yawDiff += 360;

        // Smoothly rotate player towards target
        float turnSpeed = 15.0f;
        if (Math.abs(yawDiff) > turnSpeed) {
            float newYaw = currentYaw + Math.signum(yawDiff) * turnSpeed;
            mc.player.setYaw(newYaw);
        } else {
            mc.player.setYaw(targetYaw);
        }

        // If not facing the right direction, just turn
        if (Math.abs(yawDiff) > 60) {
            mc.options.forwardKey.setPressed(false);
            return;
        }

        BlockPos inFront = playerPos.offset(mc.player.getHorizontalFacing());
        BlockPos inFrontUp = inFront.up();
        BlockState frontState = mc.world.getBlockState(inFront);
        BlockState frontUpState = mc.world.getBlockState(inFrontUp);

        // Is there a solid block blocking the way?
        boolean blockInFront = !frontState.isAir() && frontState.isSolidBlock(mc.world, inFront);
        boolean spaceAbove = frontUpState.isAir();

        // If blocked and can't walk through, try to go around (but don't jump)
        if (blockInFront || mc.player.horizontalCollision) {
            mc.options.forwardKey.setPressed(false);
            mc.options.sprintKey.setPressed(false);

            // Try to strafe around
            BlockPos leftPos = playerPos.offset(mc.player.getHorizontalFacing().rotateYCounterclockwise());
            BlockPos rightPos = playerPos.offset(mc.player.getHorizontalFacing().rotateYClockwise());

            boolean leftOpen = mc.world.getBlockState(leftPos).isAir() &&
                              mc.world.getBlockState(leftPos.up()).isAir();
            boolean rightOpen = mc.world.getBlockState(rightPos).isAir() &&
                               mc.world.getBlockState(rightPos.up()).isAir();

            if (leftOpen && !rightOpen) {
                mc.options.leftKey.setPressed(true);
                mc.options.rightKey.setPressed(false);
            } else if (rightOpen && !leftOpen) {
                mc.options.leftKey.setPressed(false);
                mc.options.rightKey.setPressed(true);
            } else if (leftOpen && rightOpen) {
                boolean goLeft = (System.currentTimeMillis() / 500) % 2 == 0;
                mc.options.leftKey.setPressed(goLeft);
                mc.options.rightKey.setPressed(!goLeft);
            } else {
                // Both blocked - back up
                mc.options.backKey.setPressed(true);
                mc.options.leftKey.setPressed(false);
                mc.options.rightKey.setPressed(false);
            }
            return;
        }

        // Clear strafe keys
        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
        mc.options.backKey.setPressed(false);

        // Walk forward
        mc.options.forwardKey.setPressed(true);

        // Sprint if allowed
        if (allowSprint.get()) {
            mc.options.sprintKey.setPressed(true);
        }
    }

    /**
     * Simple walk to nearest block when no blocks are directly reachable.
     * This is used when useArea is OFF and usePathfinder is OFF.
     * Scans extended area and walks towards nearest mineable block.
     */
    private void handleSimpleWalkToBlocks() {
        if (mc.player == null || mc.world == null || blocksToMine.isEmpty()) return;

        Vec3d eyePos = mc.player.getEyePos();
        double rangeSq = range.get() * range.get();

        // Check if we have any directly reachable blocks
        boolean hasReachableBlock = false;
        for (BlockPos block : blocksToMine) {
            Vec3d blockCenter = Vec3d.ofCenter(block);
            double distSq = eyePos.squaredDistanceTo(blockCenter);
            if (distSq <= rangeSq && isBlockReachable(eyePos, blockCenter)) {
                hasReachableBlock = true;
                break;
            }
        }

        // If we have reachable blocks, don't walk - just mine
        if (hasReachableBlock) {
            // Release all movement keys
            mc.options.forwardKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
            mc.options.leftKey.setPressed(false);
            mc.options.rightKey.setPressed(false);
            mc.options.backKey.setPressed(false);
            mc.options.sprintKey.setPressed(false);
            return;
        }

        // No reachable blocks - find nearest block we can walk to WITHOUT jumping first
        // This prevents the jump-mine-fail loop
        BlockPos nearestBlock = null;
        double nearestDistSq = Double.MAX_VALUE;
        BlockPos playerPos = mc.player.getBlockPos();

        // First pass: find blocks reachable WITHOUT jumping
        for (BlockPos block : blocksToMine) {
            // Only consider blocks at same level or below (no jump needed)
            if (!canWalkToBlockNoJump(playerPos, block)) continue;

            Vec3d blockCenter = Vec3d.ofCenter(block);
            double distSq = eyePos.squaredDistanceTo(blockCenter);
            if (distSq < nearestDistSq) {
                nearestDistSq = distSq;
                nearestBlock = block;
            }
        }

        // If no blocks found without jumping, don't try to jump to blocks
        // Just wait or let pathfinder handle it
        // This prevents the jump-mine-fail loop

        if (nearestBlock != null) {
            trySimpleMovementNoJump(nearestBlock);
        }
    }


    /**
     * Handle returning to mining area if player is outside
     *
     * @return true if currently returning to area (skip normal mining logic)
     */
    private boolean handleReturnToArea() {
        if (mc.player == null || mc.world == null) return false;

        BlockPos playerPos = mc.player.getBlockPos();

        // Check if player is inside the mining area
        if (isInsideMiningArea(playerPos)) {
            // Player is inside - stop returning
            if (isReturningToArea) {
                isReturningToArea = false;
                returnTarget = null;
                failedPathAttempts = 0;
                if (pathExecutor != null) {
                    pathExecutor.stop();
                    pathExecutor.releaseAllKeys();
                }
                // Release all keys
                mc.options.forwardKey.setPressed(false);
                mc.options.jumpKey.setPressed(false);
                mc.options.sneakKey.setPressed(false);
            }
            return false;
        }

        // Player is outside the mining area, but check if we can still mine blocks in the area
        // If there are reachable blocks within range, don't return - just mine!
        BlockPos reachableBlock = getFirstReachableBlock();
        if (reachableBlock != null) {
            // We can mine from here - no need to return
            if (isReturningToArea) {
                isReturningToArea = false;
                returnTarget = null;
                if (pathExecutor != null) {
                    pathExecutor.stop();
                    pathExecutor.releaseAllKeys();
                }
                mc.options.forwardKey.setPressed(false);
                mc.options.jumpKey.setPressed(false);
            }
            return false; // Allow mining to continue
        }

        // No reachable blocks - need to return to area
        double distanceToArea = getDistanceToArea(playerPos);

        // Too far - don't try to return automatically
        if (distanceToArea > maxReturnDistance.get()) {
            isReturningToArea = false;
            returnTarget = null;
            return false;
        }

        // If very close (1-3 blocks), just walk directly towards area center - no pathfinding needed
        if (distanceToArea <= 3.0) {
            return handleSimpleReturnToArea(playerPos);
        }

        // Check if pathfinder gave up - use simple movement instead
        if (failedPathAttempts >= MAX_FAILED_PATH_ATTEMPTS) {
            return handleSimpleReturnToArea(playerPos);
        }

        // Need to return to area
        if (!isReturningToArea || returnTarget == null) {
            // Find a target position inside the area
            returnTarget = findReturnTarget(playerPos);
            if (returnTarget == null) {
                failedPathAttempts++;
                // Try simple movement instead
                return handleSimpleReturnToArea(playerPos);
            }
            isReturningToArea = true;
            needsPathRecalculation = true;
        }

        // Check if pathExecutor is stuck
        if (pathExecutor != null && pathExecutor.isActive() && pathExecutor.isStuck()) {
            pathExecutor.stop();
            pathExecutor.releaseAllKeys();
            // Try simple movement when stuck
            return handleSimpleReturnToArea(playerPos);
        }

        // Use pathfinder to return
        if (pathExecutor == null || !pathExecutor.isActive() || needsPathRecalculation) {
            List<BlockPos> path = pathfinder.findPath(playerPos, returnTarget);
            if (path != null && !path.isEmpty()) {
                if (smoothPath.get()) {
                    path = pathfinder.smoothPath(path);
                }
                pathExecutor.setPath(path);
                needsPathRecalculation = false;
                failedPathAttempts = 0; // Reset on success
            } else {
                // Path not found - try simple movement
                failedPathAttempts++;
                return handleSimpleReturnToArea(playerPos);
            }
        }

        // Execute path with sneak support
        if (pathExecutor != null && pathExecutor.isActive()) {
            PathExecutor.MovementInput input = pathExecutor.tick();
            applyMovementWithSneak(input, input.jump);
        }

        return true;
    }

    /**
     * Simple return to area - just walk towards the area center without complex pathfinding.
     * Used when player is close to area or pathfinder fails.
     */
    private boolean handleSimpleReturnToArea(BlockPos playerPos) {
        if (mc.player == null || mc.world == null) return true;

        // Calculate area center
        int centerX = (pos1.get().getX() + pos2.get().getX()) / 2;
        int centerZ = (pos1.get().getZ() + pos2.get().getZ()) / 2;

        // Direction to area center
        double dx = centerX - mc.player.getX();
        double dz = centerZ - mc.player.getZ();
        double horizontalDist = Math.sqrt(dx * dx + dz * dz);

        // If very close to center, we're probably inside
        if (horizontalDist < 0.5) {
            mc.options.forwardKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
            return true;
        }

        // Calculate target yaw to look at area center
        float targetYaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
        float currentYaw = mc.player.getYaw();

        // Calculate yaw difference
        float yawDiff = targetYaw - currentYaw;
        while (yawDiff > 180) yawDiff -= 360;
        while (yawDiff < -180) yawDiff += 360;

        // Smoothly rotate player towards area center
        float rotationSpeed = 10.0f; // degrees per tick
        if (Math.abs(yawDiff) > rotationSpeed) {
            // Turn towards target
            float newYaw = currentYaw + Math.signum(yawDiff) * rotationSpeed;
            mc.player.setYaw(newYaw);
        } else {
            // Close enough, snap to target
            mc.player.setYaw(targetYaw);
        }

        // If not facing the right direction, just turn (don't walk yet)
        if (Math.abs(yawDiff) > 45) {
            // Need to turn more - don't walk forward yet
            mc.options.forwardKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
            isReturningToArea = true;
            return true;
        }

        // Facing roughly the right direction - walk forward
        mc.options.forwardKey.setPressed(true);

        // Only jump if there's an actual obstacle, not just because we're outside the area
        boolean shouldJump = false;
        if (mc.player.isOnGround()) {
            BlockPos inFront = playerPos.offset(mc.player.getHorizontalFacing());

            // Only jump if there's a solid block in front at head level or feet level
            if (mc.player.horizontalCollision) {
                // Check if it's a real wall we need to jump over
                BlockPos blockInFront = new BlockPos(inFront.getX(), playerPos.getY(), inFront.getZ());
                BlockPos blockAbove = blockInFront.up();

                boolean solidInFront = !mc.world.getBlockState(blockInFront).isAir();
                boolean airAbove = mc.world.getBlockState(blockAbove).isAir();

                // Only jump if solid block in front and air above (can jump over it)
                if (solidInFront && airAbove) {
                    shouldJump = true;
                }
            }
        }

        mc.options.jumpKey.setPressed(shouldJump);

        // Handle sneak
        if (useSneak.get()) {
            mc.options.sneakKey.setPressed(!shouldJump);
        }

        isReturningToArea = true;
        return true;
    }

    /**
     * Recalculate current layer if player is far from it (e.g., fell down)
     * This ensures the player mines the closest layer to their current position
     */
    private void recalculateLayerIfNeeded() {
        if (mc.player == null || !useArea.get() || !layerMining.get()) return;

        int playerY = mc.player.getBlockPos().getY();
        int minY = Math.min(pos1.get().getY(), pos2.get().getY());
        int maxY = Math.max(pos1.get().getY(), pos2.get().getY());
        int lHeight = layerHeight.get();
        int totalHeight = maxY - minY + 1;
        int totalLayers = (int) Math.ceil((double) totalHeight / lHeight);

        // Get current layer bounds
        int[] currentBounds = getCurrentLayerBounds();
        if (currentBounds == null) return;

        int currentLayerMinY = currentBounds[0];
        int currentLayerMaxY = currentBounds[1];

        // Check if player is far from current layer (more than 10 blocks away)
        int distanceToCurrentLayer;
        if (playerY < currentLayerMinY) {
            distanceToCurrentLayer = currentLayerMinY - playerY;
        } else if (playerY > currentLayerMaxY) {
            distanceToCurrentLayer = playerY - currentLayerMaxY;
        } else {
            distanceToCurrentLayer = 0; // Player is within current layer
        }

        // If player is more than 10 blocks from current layer, recalculate
        if (distanceToCurrentLayer > 10) {
            int bestLayer = findClosestLayerToPlayer(playerY, minY, maxY, lHeight, totalLayers);

            if (bestLayer != currentLayerIndex) {
                currentLayerIndex = bestLayer;
                initialBlocksInRange = 0;
                layerStuckCounter = 0;
                updateBlocksToMine(); // Refresh block list for new layer
            }
        }
    }

    /**
     * Find the closest layer to the player's Y position
     */
    private int findClosestLayerToPlayer(int playerY, int minY, int maxY, int lHeight, int totalLayers) {
        int bestLayer = 0;
        int bestDistance = Integer.MAX_VALUE;

        for (int layer = 0; layer < totalLayers; layer++) {
            int layerMinY, layerMaxY;

            if (topToBottom.get()) {
                // Top to bottom: layer 0 = top layers
                layerMaxY = maxY - (layer * lHeight);
                layerMinY = Math.max(minY, layerMaxY - lHeight + 1);
            } else {
                // Bottom to top: layer 0 = bottom layers
                layerMinY = minY + (layer * lHeight);
                layerMaxY = Math.min(maxY, layerMinY + lHeight - 1);
            }

            // Calculate distance from player to this layer
            int distance;
            if (playerY < layerMinY) {
                distance = layerMinY - playerY;
            } else if (playerY > layerMaxY) {
                distance = playerY - layerMaxY;
            } else {
                distance = 0; // Player is within this layer
            }

            // Prefer layers that player can reach (same level or below for top-to-bottom)
            // Add small penalty for layers above player (harder to reach without flight)
            if (playerY < layerMinY) {
                distance += 5; // Penalty for layers above player
            }

            if (distance < bestDistance) {
                bestDistance = distance;
                bestLayer = layer;
            }
        }

        return bestLayer;
    }

    /**
     * Try to switch to the next layer
     *
     * @return true if switched to a valid layer, false if no more layers
     */
    private boolean tryNextLayer() {
        if (!useArea.get() || !layerMining.get()) return false;

        int minY = Math.min(pos1.get().getY(), pos2.get().getY());
        int maxY = Math.max(pos1.get().getY(), pos2.get().getY());
        int totalHeight = maxY - minY + 1;
        int lHeight = layerHeight.get();
        int totalLayers = (int) Math.ceil((double) totalHeight / lHeight);

        int nextLayer = currentLayerIndex + 1;

        if (nextLayer < totalLayers) {
            currentLayerIndex = nextLayer;
            initialBlocksInRange = 0; // Reset block count for new layer
            layerStuckCounter = 0;
            return true;
        }

        return false; // No more layers
    }

    /**
     * Check if there's any reachable block in the current block list
     */
    private boolean hasAnyReachableBlock() {
        if (mc.player == null || blocksToMine.isEmpty()) return false;

        Vec3d eyePos = mc.player.getEyePos();
        double rangeSq = range.get() * range.get();

        for (BlockPos block : blocksToMine) {
            Vec3d blockCenter = Vec3d.ofCenter(block);
            double distSq = eyePos.squaredDistanceTo(blockCenter);
            if (distSq <= rangeSq && isBlockReachable(eyePos, blockCenter)) {
                return true;
            }
        }

        return false;
    }

    /**
     * Get current layer info for rendering/debug
     */
    private int[] getCurrentLayerBounds() {
        if (!useArea.get() || !layerMining.get()) return null;

        int minY = Math.min(pos1.get().getY(), pos2.get().getY());
        int maxY = Math.max(pos1.get().getY(), pos2.get().getY());
        int lHeight = layerHeight.get();

        int layerMinY, layerMaxY;

        if (topToBottom.get()) {
            layerMaxY = maxY - (currentLayerIndex * lHeight);
            layerMinY = Math.max(minY, layerMaxY - lHeight + 1);
        } else {
            layerMinY = minY + (currentLayerIndex * lHeight);
            layerMaxY = Math.min(maxY, layerMinY + lHeight - 1);
        }

        return new int[]{layerMinY, layerMaxY};
    }

    /**
     * Check if a position is inside the mining area
     */
    private boolean isInsideMiningArea(BlockPos pos) {
        if (!useArea.get()) return true; // No area defined, always "inside"

        int minX = Math.min(pos1.get().getX(), pos2.get().getX());
        int minY = Math.min(pos1.get().getY(), pos2.get().getY());
        int minZ = Math.min(pos1.get().getZ(), pos2.get().getZ());
        int maxX = Math.max(pos1.get().getX(), pos2.get().getX());
        int maxY = Math.max(pos1.get().getY(), pos2.get().getY());
        int maxZ = Math.max(pos1.get().getZ(), pos2.get().getZ());

        return pos.getX() >= minX && pos.getX() <= maxX &&
                pos.getY() >= minY && pos.getY() <= maxY &&
                pos.getZ() >= minZ && pos.getZ() <= maxZ;
    }

    /**
     * Get distance from position to the nearest edge of mining area
     */
    private double getDistanceToArea(BlockPos pos) {
        if (!useArea.get()) return 0;

        int minX = Math.min(pos1.get().getX(), pos2.get().getX());
        int minY = Math.min(pos1.get().getY(), pos2.get().getY());
        int minZ = Math.min(pos1.get().getZ(), pos2.get().getZ());
        int maxX = Math.max(pos1.get().getX(), pos2.get().getX());
        int maxY = Math.max(pos1.get().getY(), pos2.get().getY());
        int maxZ = Math.max(pos1.get().getZ(), pos2.get().getZ());

        // Calculate distance to nearest point in area
        int nearestX = Math.max(minX, Math.min(pos.getX(), maxX));
        int nearestY = Math.max(minY, Math.min(pos.getY(), maxY));
        int nearestZ = Math.max(minZ, Math.min(pos.getZ(), maxZ));

        double dx = pos.getX() - nearestX;
        double dy = pos.getY() - nearestY;
        double dz = pos.getZ() - nearestZ;

        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /**
     * Find a position inside the mining area to return to
     */
    private BlockPos findReturnTarget(BlockPos playerPos) {
        if (mc.world == null) return null;

        int minX = Math.min(pos1.get().getX(), pos2.get().getX());
        int minY = Math.min(pos1.get().getY(), pos2.get().getY());
        int minZ = Math.min(pos1.get().getZ(), pos2.get().getZ());
        int maxX = Math.max(pos1.get().getX(), pos2.get().getX());
        int maxY = Math.max(pos1.get().getY(), pos2.get().getY());
        int maxZ = Math.max(pos1.get().getZ(), pos2.get().getZ());

        // Find the nearest valid position inside the area
        BlockPos nearestValid = null;
        double nearestDist = Double.MAX_VALUE;

        // Check edges of the area first (most likely to be accessible)
        for (int y = minY; y <= maxY; y++) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    // Prioritize positions near the edge facing the player
                    BlockPos pos = new BlockPos(x, y, z);

                    // Check if this is a valid standing position
                    if (!ru.smole.addon.pathfinder.MovementHelper.isSafeToStandAt(mc.world, pos)) {
                        continue;
                    }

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

    /**
     * Calculate a new path to target
     */
    private void calculateNewPath(BlockPos target) {
        if (mc.player == null || pathfinder == null) return;

        BlockPos playerPos = mc.player.getBlockPos();

        // Find a position near the target where we can stand and mine from
        BlockPos miningPosition = findMiningPosition(target);

        // If no valid mining position found, try to find any safe position near player
        if (miningPosition == null) {
            miningPosition = findNearestSafePosition(target);
        }

        if (miningPosition == null) {
            // Can't find any valid position - count as failure
            failedPathAttempts++;
            needsPathRecalculation = false;
            pathRecalcCooldown = 10; // 0.5 second cooldown (was 100!)
            return;
        }

        // Don't pathfind if we're already at or very close to the mining position
        if (playerPos.equals(miningPosition) || playerPos.getSquaredDistance(miningPosition) < 2) {
            // Check if we can actually reach the target from here
            Vec3d eyePos = mc.player.getEyePos();
            Vec3d targetCenter = Vec3d.ofCenter(target);
            double distSq = eyePos.squaredDistanceTo(targetCenter);
            double rangeSq = range.get() * range.get();

            if (distSq <= rangeSq && isBlockReachable(eyePos, targetCenter)) {
                // We can mine from here - stop pathfinding
                needsPathRecalculation = false;
                failedPathAttempts = 0;
                if (pathExecutor != null) {
                    pathExecutor.stop();
                    pathExecutor.releaseAllKeys();
                }
                return;
            }
        }

        // Calculate path
        List<BlockPos> path = pathfinder.findPath(playerPos, miningPosition);

        if (path != null && !path.isEmpty()) {
            if (smoothPath.get()) {
                path = pathfinder.smoothPath(path);
            }

            pathExecutor.setPath(path);
            lastPathTarget = target;
            needsPathRecalculation = false;
            failedPathAttempts = 0;
            pathRecalcCooldown = 5; // Small cooldown (was 20)
        } else {
            // A* failed to find path
            failedPathAttempts++;
            needsPathRecalculation = false;
            pathRecalcCooldown = 10; // 0.5 second cooldown (was 100!)
        }
    }

    /**
     * Find the nearest safe position that we can walk to, prioritizing positions towards target
     */
    private BlockPos findNearestSafePosition(BlockPos target) {
        if (mc.world == null || mc.player == null) return null;

        BlockPos playerPos = mc.player.getBlockPos();
        BlockPos bestPos = null;
        double bestScore = Double.MAX_VALUE;

        // Search around the player - reduced radius for performance
        int searchRadius = 5;
        double playerDistToTarget = playerPos.getSquaredDistance(target);

        for (int dx = -searchRadius; dx <= searchRadius; dx++) {
            for (int dz = -searchRadius; dz <= searchRadius; dz++) {
                for (int dy = -2; dy <= 2; dy++) {
                    BlockPos pos = playerPos.add(dx, dy, dz);

                    if (!ru.smole.addon.pathfinder.MovementHelper.isSafeToStandAt(mc.world, pos)) {
                        continue;
                    }

                    double distToTarget = pos.getSquaredDistance(target);

                    // Must be closer to target than player is
                    if (distToTarget >= playerDistToTarget) {
                        continue;
                    }

                    double distToPlayer = pos.getSquaredDistance(playerPos);
                    double score = distToTarget + distToPlayer * 0.5;

                    if (score < bestScore) {
                        bestScore = score;
                        bestPos = pos;

                        // Early exit if we found a very good position
                        if (distToPlayer < 4 && distToTarget < playerDistToTarget * 0.5) {
                            return bestPos;
                        }
                    }
                }
            }
        }

        return bestPos;
    }

    /**
     * Find a position from which we can mine the target block
     * miningDistance setting determines the preferred distance to stand from target
     */
    private BlockPos findMiningPosition(BlockPos target) {
        if (mc.world == null || mc.player == null) return null;

        // miningDistance: how close we want to be to the target block
        // Lower value = get closer before mining, Higher value = mine from further away
        double targetDistance = miningDistance.get();
        double maxRange = range.get() - 0.3; // Max distance we can reach
        BlockPos playerPos = mc.player.getBlockPos();

        BlockPos bestPos = null;
        double bestScore = Double.MAX_VALUE;

        // Search radius based on target distance (search wider for small distances)
        int searchRadius = Math.max((int) Math.ceil(targetDistance) + 2, (int) Math.ceil(maxRange));

        for (int dx = -searchRadius; dx <= searchRadius; dx++) {
            for (int dz = -searchRadius; dz <= searchRadius; dz++) {
                for (int dy = -2; dy <= 2; dy++) {
                    BlockPos pos = target.add(dx, dy, dz);

                    // Distance from potential standing position to target
                    double distToTargetSq = pos.getSquaredDistance(target);
                    double distToTarget = Math.sqrt(distToTargetSq);

                    // Must be within mining range (can't stand inside the block itself)
                    if (distToTarget > maxRange) continue;
                    if (distToTarget < 0.5) continue; // Can't stand inside block

                    // Check if we can stand here
                    if (!ru.smole.addon.pathfinder.MovementHelper.isSafeToStandAt(mc.world, pos)) {
                        continue;
                    }

                    // Check if target block would be reachable from this position (pitch check)
                    Vec3d potentialEyePos = new Vec3d(pos.getX() + 0.5, pos.getY() + 1.62, pos.getZ() + 0.5);
                    Vec3d targetCenter = Vec3d.ofCenter(target);
                    if (!isBlockReachable(potentialEyePos, targetCenter)) {
                        continue;
                    }

                    double distToPlayerSq = pos.getSquaredDistance(playerPos);

                    // Score calculation:
                    // 1. STRONGLY prefer positions close to target mining distance
                    double distanceDiff = Math.abs(distToTarget - targetDistance);
                    double distancePenalty = distanceDiff * 10.0; // High weight!

                    // 2. Small penalty for walking distance (we WANT to walk closer)
                    double walkPenalty = Math.sqrt(distToPlayerSq) * 0.5;

                    // 3. Prefer same Y level
                    double yPenalty = Math.abs(pos.getY() - playerPos.getY()) * 3.0;

                    double score = distancePenalty + walkPenalty + yPenalty;

                    if (score < bestScore) {
                        bestScore = score;
                        bestPos = pos;

                        // Early exit if position is perfect (at target distance and close to player)
                        if (distanceDiff < 0.3 && distToPlayerSq < 4) {
                            return bestPos;
                        }
                    }
                }
            }
        }

        return bestPos;
    }

    /**
     * Updates the rotation based on the selected pattern.
     * Ellipse pattern creates smooth sweeping motion like a real player holding LMB.
     */
    private void updateRotation() {
        float minP = minPitch.get().floatValue();
        float maxP = maxPitch.get().floatValue();

        // Find the first reachable block
        BlockPos nearest = getFirstReachableBlock();

        if (nearest != null) {
            // Update base rotation towards nearest reachable block
            Vec3d targetVec = getTargetPoint(nearest);
            float targetYaw = getYaw(targetVec);
            float targetPitch = getPitch(targetVec);

            // Clamp target pitch to user-defined range
            targetPitch = MathHelper.clamp(targetPitch, minP, maxP);

            // Smoothly move base towards target (slower to allow pattern to be visible)
            float baseSpeed = 3.0f;
            baseYaw = lerpAngle(baseYaw, targetYaw, baseSpeed);
            basePitch = lerpAngle(basePitch, targetPitch, baseSpeed);
        }

        switch (rotationPattern.get()) {
            case Ellipse -> updatePatternRotation(new ru.smole.addon.feature.superminer.pattern.EllipsePattern());
            case Limacon -> updatePatternRotation(new ru.smole.addon.feature.superminer.pattern.LimaconPattern());
            case Lissajous -> updatePatternRotation(new ru.smole.addon.feature.superminer.pattern.LissajousPattern());
            case Spiral -> updatePatternRotation(new ru.smole.addon.feature.superminer.pattern.SpiralPattern());
            case Zigzag -> updatePatternRotation(new ru.smole.addon.feature.superminer.pattern.ZigzagPattern());
            case Random -> updatePatternRotation(new ru.smole.addon.feature.superminer.pattern.RandomPattern());
            case Sine -> updatePatternRotation(new ru.smole.addon.feature.superminer.pattern.SinePattern());
            case Heart -> updatePatternRotation(new ru.smole.addon.feature.superminer.pattern.HeartPattern());
            case Direct -> updateDirectRotation();
        }

        // Clamp final pitch to user-defined range
        serverPitch = MathHelper.clamp(serverPitch, minP, maxP);
    }

    /**
     * Get the best reachable block to mine.
     * Uses "sticky" targeting - keeps mining the same block until it's broken or unreachable.
     * This prevents the "jumping between blocks" issue.
     * Also has stuck detection - if same block for too long, try another.
     * Also sets nextMineTarget to the block that will be mined after current one.
     */
    private BlockPos getFirstReachableBlock() {
        if (mc.player == null || mc.world == null || blocksToMine.isEmpty()) {
            nextMineTarget = null;
            return null;
        }

        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        double rangeSq = range.get() * range.get();

        // IMPORTANT: If we're currently breaking a block, DON'T switch target!
        // Wait until the block is actually broken (becomes air)
        if (currentlyBreakingBlock != null && mc.world != null) {
            BlockState breakingState = mc.world.getBlockState(currentlyBreakingBlock);
            if (!breakingState.isAir() && breakingState.getHardness(mc.world, currentlyBreakingBlock) >= 0) {
                // Block still exists and is breakable - keep targeting it
                Vec3d blockCenter = Vec3d.ofCenter(currentlyBreakingBlock);
                double distSq = eyePos.squaredDistanceTo(blockCenter);

                // Make sure it's still in range and reachable
                if (distSq <= rangeSq && isBlockReachable(eyePos, blockCenter)) {
                    // Update sticky target to match what we're breaking
                    if (stickyTarget == null || !stickyTarget.equals(currentlyBreakingBlock)) {
                        stickyTarget = currentlyBreakingBlock;
                        stickyTargetTicks = 0;
                    }
                    return currentlyBreakingBlock;
                }
            }
        }

        // First, check if sticky target is still valid
        if (stickyTarget != null) {
            stickyTargetTicks++;

            // Check for stuck - if targeting same block too long, force switch
            if (stickyTargetTicks > MAX_STICKY_TICKS) {
                stickyTarget = null;
                stickyTargetTicks = 0;
                currentlyBreakingBlock = null;
                breakingBlockTicks = 0;
                // Will find new target below
            } else {
                Vec3d blockCenter = Vec3d.ofCenter(stickyTarget);
                double distSq = eyePos.squaredDistanceTo(blockCenter);

                // Check if still in range
                if (distSq <= rangeSq) {
                    // Check if block is still there and breakable
                    BlockState state = mc.world.getBlockState(stickyTarget);
                    if (!state.isAir() && state.getHardness(mc.world, stickyTarget) >= 0) {
                        // Check if still reachable (no unbreakable blocks in the way)
                        if (isBlockReachable(eyePos, blockCenter)) {
                            // Block is valid - keep mining it! Don't switch to another block
                            // even if a closer one appears
                            findNextMineTarget(stickyTarget, eyePos, playerPos, rangeSq);
                            return stickyTarget; // Keep mining same block
                        }
                    }
                }
                // Sticky target is no longer valid, clear it
                stickyTarget = null;
                stickyTargetTicks = 0;
                currentlyBreakingBlock = null;
                breakingBlockTicks = 0;
            }
        }

        // If we had a nextMineTarget, try to use it first (for consistency with render)
        if (nextMineTarget != null) {
            Vec3d blockCenter = Vec3d.ofCenter(nextMineTarget);
            double distSq = eyePos.squaredDistanceTo(blockCenter);

            if (distSq <= rangeSq) {
                BlockState state = mc.world.getBlockState(nextMineTarget);
                if (!state.isAir() && state.getHardness(mc.world, nextMineTarget) >= 0) {
                    if (isBlockAccessible(playerPos, nextMineTarget) && isBlockReachable(eyePos, blockCenter)) {
                        if (blocksToMine.contains(nextMineTarget)) {
                            // Use nextMineTarget as new sticky target
                            stickyTarget = nextMineTarget;
                            stickyTargetTicks = 0;
                            // Find new next target
                            findNextMineTarget(stickyTarget, eyePos, playerPos, rangeSq);
                            return stickyTarget;
                        }
                    }
                }
            }
            // nextMineTarget is no longer valid
            nextMineTarget = null;
        }

        // Find new target - closest reachable block
        BlockPos firstTarget = null;
        double firstDistSq = Double.MAX_VALUE;
        BlockPos secondTarget = null;
        double secondDistSq = Double.MAX_VALUE;

        for (BlockPos pos : blocksToMine) {
            Vec3d blockCenter = Vec3d.ofCenter(pos);
            double distSq = eyePos.squaredDistanceTo(blockCenter);

            // Must be within range
            if (distSq > rangeSq) continue;

            // Double check block is still valid (not air, not unbreakable)
            BlockState state = mc.world.getBlockState(pos);
            if (state.isAir()) continue;
            if (state.getHardness(mc.world, pos) < 0) continue; // Skip bedrock/unbreakable

            // Check if block is accessible (not too high to reach)
            if (!isBlockAccessible(playerPos, pos)) continue;

            // Must be reachable (pitch within limits + no unbreakable blocks in way)
            if (!isBlockReachable(eyePos, blockCenter)) continue;

            // Track closest and second closest
            if (distSq < firstDistSq) {
                // Current first becomes second
                secondTarget = firstTarget;
                secondDistSq = firstDistSq;
                // New first
                firstTarget = pos;
                firstDistSq = distSq;
            } else if (distSq < secondDistSq) {
                secondTarget = pos;
                secondDistSq = distSq;
            }
        }

        if (firstTarget != null) {
            stickyTarget = firstTarget;
            stickyTargetTicks = 0;
            nextMineTarget = secondTarget; // May be null if only one target
            return firstTarget;
        }

        // No reachable blocks found - clear all
        stickyTarget = null;
        stickyTargetTicks = 0;
        nextMineTarget = null;
        return null;
    }

    /**
     * Find the next block to mine after the current one.
     * Finds the closest reachable block that isn't the current target.
     */
    private void findNextMineTarget(BlockPos currentBlock, Vec3d eyePos, BlockPos playerPos, double rangeSq) {
        nextMineTarget = null;
        double bestDistSq = Double.MAX_VALUE;

        for (BlockPos pos : blocksToMine) {
            // Skip current block
            if (pos.equals(currentBlock)) continue;

            Vec3d blockCenter = Vec3d.ofCenter(pos);
            double distSq = eyePos.squaredDistanceTo(blockCenter);

            // Must be within range
            if (distSq > rangeSq) continue;

            // Skip if not closer than current best
            if (distSq >= bestDistSq) continue;

            // Double check block is still valid
            BlockState state = mc.world.getBlockState(pos);
            if (state.isAir()) continue;
            if (state.getHardness(mc.world, pos) < 0) continue;

            // Check if block is accessible
            if (!isBlockAccessible(playerPos, pos)) continue;

            // Must be reachable (this checks for walls/obstacles)
            if (!isBlockReachable(eyePos, blockCenter)) continue;

            // This is the new best next target
            nextMineTarget = pos;
            bestDistSq = distSq;
        }
    }

    /**
     * Check if a block is accessible for MINING - can the player look at and hit the block?
     * This is about reach distance and line of sight, not about walking to it.
     */
    private boolean isBlockAccessible(BlockPos playerPos, BlockPos blockPos) {
        int heightDiff = blockPos.getY() - playerPos.getY();

        // Block is at same level or below - always accessible for mining
        if (heightDiff <= 0) return true;

        // Block is 1-2 blocks above - accessible by looking up
        if (heightDiff <= 2) return true;

        // Block is 3+ blocks above - check if we're close enough horizontally to look up at it
        double horizontalDistSq =
            (blockPos.getX() - playerPos.getX()) * (blockPos.getX() - playerPos.getX()) +
            (blockPos.getZ() - playerPos.getZ()) * (blockPos.getZ() - playerPos.getZ());

        // If within 2 blocks horizontally, we can reach blocks up to 4 high by looking up
        if (horizontalDistSq <= 4 && heightDiff <= 4) return true;

        // Block is too high to reach
        return false;
    }

    /**
     * Check if player can WALK to a block position WITHOUT jumping.
     * Used to find blocks that can be reached by just walking.
     */
    private boolean canWalkToBlockNoJump(BlockPos playerPos, BlockPos targetPos) {
        int heightDiff = targetPos.getY() - playerPos.getY();

        // Can walk to blocks at same level or below (no jump needed)
        return heightDiff <= 0;
    }

    /**
     * Check if player can WALK to a block position (may require 1 block jump).
     * Player can only jump 1 block high without effects.
     */
    private boolean canWalkToBlock(BlockPos playerPos, BlockPos targetPos) {
        int heightDiff = targetPos.getY() - playerPos.getY();

        // Can walk to blocks at same level or below
        if (heightDiff <= 0) return true;

        // Can jump up 1 block only if jump is allowed
        if (heightDiff == 1 && allowJump.get()) return true;

        // Can't reach blocks 2+ blocks above by walking
        return false;
    }

    /**
     * Update rotation using a pattern
     */
    private void updatePatternRotation(RotationPattern pattern) {
        double speedValue = patternSpeed.get();
        patternAngle = (patternAngle + speedValue) % 360.0;

        double halfWidth = patternWidth.get() / 2.0;
        double halfHeight = patternHeight.get() / 2.0;

        float[] offsets = pattern.calculate(patternAngle, halfWidth, halfHeight);
        float yawOffset = offsets[0];
        float pitchOffset = offsets[1];

        // Clamp pitch offset
        float maxPitchOffset = Math.min((float) halfHeight, 30f);
        pitchOffset = MathHelper.clamp(pitchOffset, -maxPitchOffset, maxPitchOffset);

        float minP = minPitch.get().floatValue();
        float maxP = maxPitch.get().floatValue();

        serverYaw = baseYaw + yawOffset;
        serverPitch = MathHelper.clamp(basePitch + pitchOffset, minP, maxP);
    }

    /**
     * Direct rotation - move directly to target block with smooth interpolation
     */
    private void updateDirectRotation() {
        // Find the first reachable block
        BlockPos nearest = getFirstReachableBlock();
        if (nearest == null) return;

        float minP = minPitch.get().floatValue();
        float maxP = maxPitch.get().floatValue();

        Vec3d targetVec = getTargetPoint(nearest);
        float targetYaw = getYaw(targetVec);
        float targetPitch = getPitch(targetVec);

        // Clamp pitch to user-defined range
        targetPitch = MathHelper.clamp(targetPitch, minP, maxP);

        // Use smooth interpolation - speed is now a smoothing factor (lower = smoother)
        float smoothFactor = rotationSpeed.get().floatValue() / 180f; // Normalize to 0-1 range
        smoothFactor = MathHelper.clamp(smoothFactor, 0.05f, 1.0f);

        serverYaw = smoothLerpAngle(serverYaw, targetYaw, smoothFactor);
        serverPitch = smoothLerpAngle(serverPitch, targetPitch, smoothFactor);

        // Also update base for when switching patterns
        baseYaw = serverYaw;
        basePitch = serverPitch;
    }

    /**
     * Smooth interpolation for angles using exponential easing
     * This creates natural-looking movement that slows down as it approaches target
     */
    private float smoothLerpAngle(float current, float target, float smoothFactor) {
        float diff = wrapDegrees(target - current);

        // Exponential smoothing - moves faster when far, slower when close
        float delta = diff * smoothFactor;

        // Ensure minimum movement to eventually reach target
        if (Math.abs(diff) > 0.1f && Math.abs(delta) < 0.1f) {
            delta = Math.signum(diff) * 0.1f;
        }

        // Snap to target if very close
        if (Math.abs(diff) < 0.5f) {
            return target;
        }

        return current + delta;
    }

    /**
     * Simple linear interpolation for angles (used by patterns)
     */
    private float lerpAngle(float current, float target, float speed) {
        float diff = wrapDegrees(target - current);
        if (Math.abs(diff) <= speed) {
            return target;
        }
        return current + Math.signum(diff) * speed;
    }

    /**
     * Get the block the player is looking at based on SERVER rotation (serverYaw/serverPitch)
     * Returns any solid block within range
     */
    private BlockPos getBlockLookingAt() {
        if (mc.player == null || mc.world == null) return null;

        Vec3d eyePos = mc.player.getEyePos();
        // Use server rotation (not client) since we don't change client view
        Vec3d lookVec = getVectorForRotation(serverPitch, serverYaw);
        Vec3d endPos = eyePos.add(lookVec.multiply(range.get()));

        BlockHitResult hitResult = mc.world.raycast(new RaycastContext(
                eyePos,
                endPos,
                RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.NONE,
                mc.player
        ));

        if (hitResult.getType() == HitResult.Type.BLOCK) {
            BlockPos pos = hitResult.getBlockPos();

            // Only return if this block is in our blocksToMine list
            // This ensures we only mine blocks that pass all filters
            if (blocksToMine.contains(pos)) {
                return pos;
            }
        }

        return null;
    }

    private void updateBlocksToMine() {
        blocksToMine.clear();

        if (mc.player == null || mc.world == null) return;

        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        double rangeSq = range.get() * range.get();

        // When using area with pathfinder, we want to find ALL blocks in the area
        // not just those within mining range
        boolean includeAllInArea = useArea.get() && usePathfinder.get();

        // Extended scan - when not using area, scan larger radius to find blocks to walk to
        // This is used when no blocks are directly reachable
        double extendedRange = range.get() * 3; // Scan 3x range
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
            // Use extended range for scanning when not using area
            int radius = (int) Math.ceil(extendedRange);
            minX = playerPos.getX() - radius;
            minY = playerPos.getY() - radius;
            minZ = playerPos.getZ() - radius;
            maxX = playerPos.getX() + radius;
            maxY = playerPos.getY() + radius;
            maxZ = playerPos.getZ() + radius;
        }

        // Calculate layer Y bounds if layer mining is enabled
        int layerMinY = minY;
        int layerMaxY = maxY;

        if (useArea.get() && layerMining.get()) {
            int totalHeight = maxY - minY + 1;
            int lHeight = layerHeight.get();
            int totalLayers = (int) Math.ceil((double) totalHeight / lHeight);

            // Clamp layer index to valid range
            if (currentLayerIndex >= totalLayers) {
                currentLayerIndex = totalLayers - 1;
            }

            if (topToBottom.get()) {
                // Top to bottom: layer 0 = top layers
                layerMaxY = maxY - (currentLayerIndex * lHeight);
                layerMinY = Math.max(minY, layerMaxY - lHeight + 1);
            } else {
                // Bottom to top: layer 0 = bottom layers
                layerMinY = minY + (currentLayerIndex * lHeight);
                layerMaxY = Math.min(maxY, layerMinY + lHeight - 1);
            }
        }

        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                // Skip blocks outside current layer
                if (useArea.get() && layerMining.get()) {
                    if (y < layerMinY || y > layerMaxY) continue;
                }

                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);

                    Vec3d blockCenter = Vec3d.ofCenter(pos);
                    double distSq = eyePos.squaredDistanceTo(blockCenter);

                    // Skip blocks outside extended range
                    if (!useArea.get() && distSq > extendedRangeSq) continue;

                    // Only filter by range if using area without pathfinder
                    if (useArea.get() && !includeAllInArea && distSq > rangeSq) continue;

                    // Check basic block validity
                    BlockState state = mc.world.getBlockState(pos);
                    if (state.isAir()) continue;
                    if (state.getHardness(mc.world, pos) < 0) continue; // Skip bedrock/unbreakable

                    Block block = state.getBlock();
                    if (listMode.get() == ListMode.Whitelist) {
                        if (!whitelist.get().contains(block)) continue;
                    } else if (listMode.get() == ListMode.Blacklist) {
                        if (blacklist.get().contains(block)) continue;
                    }

                    // Add block to list - reachability will be checked when selecting target
                    blocksToMine.add(pos);
                }
            }
        }

        // Sort blocks by distance, but prefer blocks that don't require jumping
        // Blocks requiring jump (above player level) get a distance penalty
        BlockPos sortPlayerPos = mc.player.getBlockPos();
        blocksToMine.sort(Comparator.comparingDouble(pos -> {
            double baseDist = eyePos.squaredDistanceTo(Vec3d.ofCenter(pos));

            // If jump is disabled, heavily penalize blocks that require jumping
            if (!allowJump.get()) {
                int heightDiff = pos.getY() - sortPlayerPos.getY();
                if (heightDiff > 0) {
                    // Block is above player - requires jump to walk to
                    // Add significant penalty to prefer walkable blocks
                    baseDist += 1000.0 * heightDiff;
                }
            }

            return baseDist;
        }));
    }

    /**
     * Click mode - simulates clicking LMB once per block.
     * Uses keybinds to trigger attack action naturally.
     */
    private void mineBlockClick(BlockPos pos) {
        if (mc.player == null || mc.world == null) return;
        if (pos == null) return;

        // Simulate a single click by pressing and releasing attack key
        // This triggers Minecraft's natural attack/mining logic
        KeyBinding attackKey = mc.options.attackKey;
        IKeyBindingAccessor accessor = (IKeyBindingAccessor) attackKey;

        // Increment timesPressed to register a click (like KeyBinding.onTick does)
        accessor.setTimesPressed(accessor.getTimesPressed() + 1);
        attackKey.setPressed(true);

        // Will be released next tick when we don't call this method
    }

    /**
     * Hold mode - simulates holding LMB continuously.
     * Just keeps the attack key pressed and lets Minecraft handle the mining.
     * This is exactly how a real player holds left mouse button.
     * Optionally resets the hold periodically to prevent stuck mining.
     *
     * @param pos The block position we're looking at (used for validation)
     */
    private void mineBlockHold(BlockPos pos) {
        if (mc.player == null || mc.world == null) return;

        // Check what block we're actually looking at right now
        BlockPos lookingAt = getBlockLookingAt();

        // Track the block we're currently breaking
        if (lookingAt != null && blocksToMine.contains(lookingAt)) {
            BlockState lookingAtState = mc.world.getBlockState(lookingAt);
            if (!lookingAtState.isAir() && lookingAtState.getHardness(mc.world, lookingAt) >= 0) {
                // We're looking at a valid block to mine
                if (currentlyBreakingBlock == null || !currentlyBreakingBlock.equals(lookingAt)) {
                    // Started breaking a new block
                    currentlyBreakingBlock = lookingAt;
                    breakingBlockTicks = 0;
                } else {
                    // Still breaking the same block
                    breakingBlockTicks++;
                }
            }
        }

        // Check if the block we were breaking is now air (broken!)
        if (currentlyBreakingBlock != null) {
            BlockState breakingState = mc.world.getBlockState(currentlyBreakingBlock);
            if (breakingState.isAir()) {
                // Block was broken! Now we can switch target
                currentlyBreakingBlock = null;
                breakingBlockTicks = 0;
            }
        }

        // Check if we have a valid block to mine (not just any block in the list)
        // We need a block that is actually reachable right now
        BlockPos reachableTarget = getFirstReachableBlock();
        boolean hasReachableBlock = reachableTarget != null;

        // If there are reachable blocks to mine, keep the attack key pressed
        if (hasReachableBlock) {
            // Handle hold reset if enabled
            if (holdReset.get()) {
                holdResetTimer++;
                int resetIntervalTicks = (int) (holdResetInterval.get() * 20); // Convert seconds to ticks

                // Check if we're in the brief pause after releasing
                if (isInResetPause) {
                    resetPauseTicks++;
                    // Keep key released for 2 ticks (100ms) to simulate real release
                    if (resetPauseTicks >= 2) {
                        isInResetPause = false;
                        resetPauseTicks = 0;
                        // Re-press the key
                        setAttackKeyPressed(true);
                        attackKeyPressed = true;
                    }
                    return;
                }

                // Check if it's time to reset
                if (holdResetTimer >= resetIntervalTicks) {
                    holdResetTimer = 0;
                    isInResetPause = true;
                    // Release the key
                    setAttackKeyPressed(false);
                    attackKeyPressed = false;
                    return;
                }
            }

            // Keep attack key pressed - Minecraft will handle the mining automatically
            // Just like a real player holding LMB
            if (!attackKeyPressed) {
                setAttackKeyPressed(true);
                attackKeyPressed = true;
            }
        } else {
            // No reachable blocks - release and reset timers
            // This allows the player to walk to other blocks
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
     * Sets the attack key state - simulates holding/releasing left mouse button
     * Based on reference KeybindHandler.realSetKeyBindState
     */
    private void setAttackKeyPressed(boolean pressed) {
        KeyBinding attackKey = mc.options.attackKey;
        if (pressed) {
            // Simulate key press - need to call both setPressed AND timesPressed
            // This is how the reference does it with KeyBinding.onTick() + setKeyBindState()
            if (!attackKey.isPressed()) {
                // Increment timesPressed to simulate a fresh key press
                IKeyBindingAccessor accessor = (IKeyBindingAccessor) attackKey;
                accessor.setTimesPressed(accessor.getTimesPressed() + 1);
            }
            attackKey.setPressed(true);
        } else {
            attackKey.setPressed(false);
        }
    }

    /**
     * Quick check if a block is within pitch limits (no raycast).
     * Used for filtering blocks before adding to the list.
     */
    private boolean isBlockWithinPitchLimits(Vec3d eyePos, Vec3d blockCenter) {
        float maxP = maxPitch.get().floatValue();
        float minP = minPitch.get().floatValue();

        double dx = blockCenter.x - eyePos.x;
        double dy = blockCenter.y - eyePos.y;
        double dz = blockCenter.z - eyePos.z;
        double horizontalDist = Math.sqrt(dx * dx + dz * dz);

        // Block is directly above player's head with very small horizontal distance - can't reach
        if (dy > 0.5 && horizontalDist < 0.3) {
            return false;
        }

        // Blocks directly below player - these are reachable by looking down
        if (dy < 0 && dy > -3.0 && horizontalDist < 1.0) {
            return true;
        }

        // Blocks very far below with small horizontal distance - can't reach
        if (dy < -4.0 && horizontalDist < 0.3) {
            return false;
        }

        // Calculate the target point we would aim at
        Vec3d targetPoint;
        if (dy > 0 && horizontalDist < 1.5) {
            targetPoint = new Vec3d(blockCenter.x, blockCenter.y - 0.5, blockCenter.z);
        } else if (dy < -1 && horizontalDist < 1.5) {
            targetPoint = new Vec3d(blockCenter.x, blockCenter.y + 0.5, blockCenter.z);
        } else {
            targetPoint = blockCenter;
        }

        double targetDx = targetPoint.x - eyePos.x;
        double targetDy = targetPoint.y - eyePos.y;
        double targetDz = targetPoint.z - eyePos.z;
        double targetHorizDist = Math.sqrt(targetDx * targetDx + targetDz * targetDz);

        float requiredPitch = (float) -Math.toDegrees(Math.atan2(targetDy, targetHorizDist));

        return requiredPitch <= maxP && requiredPitch >= minP;
    }

    /**
     * Check if a block is reachable - can the player look at it and hit it?
     * Checks pitch limits and geometric reachability
     */
    private boolean isBlockReachable(Vec3d eyePos, Vec3d blockCenter) {
        // Use user-defined pitch limits
        float maxP = maxPitch.get().floatValue();
        float minP = minPitch.get().floatValue();

        double dx = blockCenter.x - eyePos.x;
        double dy = blockCenter.y - eyePos.y;
        double dz = blockCenter.z - eyePos.z;
        double horizontalDist = Math.sqrt(dx * dx + dz * dz);

        // Block is directly above player's head with very small horizontal distance
        if (dy > 0.5 && horizontalDist < 0.3) {
            // Can't hit blocks directly above - need to move away
            return false;
        }


        // Blocks very far below with small horizontal distance
        if (dy < -4.0 && horizontalDist < 0.3) {
            return false;
        }

        // Calculate the target point we would aim at (same logic as getTargetPoint)
        Vec3d targetPoint;
        if (dy > 0 && horizontalDist < 1.5) {
            // Block above - aim at bottom face
            targetPoint = new Vec3d(blockCenter.x, blockCenter.y - 0.5, blockCenter.z);
        } else if (dy < -1 && horizontalDist < 1.5) {
            // Block below - aim at top face
            targetPoint = new Vec3d(blockCenter.x, blockCenter.y + 0.5, blockCenter.z);
        } else {
            targetPoint = blockCenter;
        }

        // Calculate required pitch to look at target point
        double targetDx = targetPoint.x - eyePos.x;
        double targetDy = targetPoint.y - eyePos.y;
        double targetDz = targetPoint.z - eyePos.z;
        double targetHorizDist = Math.sqrt(targetDx * targetDx + targetDz * targetDz);

        float requiredPitch = (float) -Math.toDegrees(Math.atan2(targetDy, targetHorizDist));

        // Check if pitch is within user-defined limits
        if (requiredPitch > maxP || requiredPitch < minP) {
            return false;
        }

        // Raycast check - ensure we can actually hit this block (no obstacles in the way)
        if (mc.world != null && mc.player != null) {
            // Get the block position from blockCenter
            BlockPos targetBlockPos = new BlockPos(
                    (int) Math.floor(blockCenter.x),
                    (int) Math.floor(blockCenter.y),
                    (int) Math.floor(blockCenter.z)
            );

            // First, check for any unbreakable blocks between player and target
            // This catches blocks that turned into bedrock temporarily
            if (hasUnbreakableBlockBetween(eyePos, targetPoint, targetBlockPos)) {
                return false;
            }

            // Perform raycast from eye to target point using COLLIDER for accurate hit detection
            RaycastContext raycastContext = new RaycastContext(
                    eyePos,
                    targetPoint,
                    RaycastContext.ShapeType.COLLIDER,
                    RaycastContext.FluidHandling.NONE,
                    mc.player
            );

            BlockHitResult hitResult = mc.world.raycast(raycastContext);

            // Check if we hit the target block or something else
            if (hitResult != null && hitResult.getType() == HitResult.Type.BLOCK) {
                BlockPos hitPos = hitResult.getBlockPos();
                // If we hit a different block, the target is NOT reachable
                // We can't mine through walls!
                if (!hitPos.equals(targetBlockPos)) {
                    // Check if the hit block is adjacent to target (we might be hitting the edge)
                    int hitDx = Math.abs(hitPos.getX() - targetBlockPos.getX());
                    int hitDy = Math.abs(hitPos.getY() - targetBlockPos.getY());
                    int hitDz = Math.abs(hitPos.getZ() - targetBlockPos.getZ());

                    // If hit block is not adjacent to target, it's definitely blocking
                    if (hitDx > 1 || hitDy > 1 || hitDz > 1) {
                        return false; // Block in the way
                    }

                    // If adjacent, check if hit block is in our mining list
                    // If it's in the list, we'll mine it first (sorted by distance)
                    if (!blocksToMine.contains(hitPos)) {
                        return false; // Hit a block that we won't mine - can't reach target
                    }
                }
            }
            // Don't fail on MISS - block might still be reachable
        }

        return true;
    }

    /**
     * Check if there are any unbreakable blocks (bedrock, etc.) between the player's eye and the target.
     * This catches blocks that temporarily turned into bedrock after being mined.
     * Uses simple ray marching to check blocks along the path.
     */
    private boolean hasUnbreakableBlockBetween(Vec3d start, Vec3d end, BlockPos targetPos) {
        if (mc.world == null) return false;

        Vec3d direction = end.subtract(start);
        double distance = direction.length();

        if (distance < 0.1) return false;

        // Normalize direction
        Vec3d step = direction.normalize().multiply(0.3); // Step by 0.3 blocks for more precision
        Vec3d current = start.add(step); // Start one step ahead to avoid checking player's position

        int maxSteps = (int) (distance / 0.3) + 1;

        for (int i = 0; i < maxSteps; i++) {
            BlockPos checkPos = new BlockPos(
                    (int) Math.floor(current.x),
                    (int) Math.floor(current.y),
                    (int) Math.floor(current.z)
            );

            // Skip the target block itself - we want to reach it
            if (!checkPos.equals(targetPos)) {
                BlockState state = mc.world.getBlockState(checkPos);

                // Only block if this is an UNBREAKABLE block (hardness < 0, like bedrock)
                // This catches blocks that temporarily turned into bedrock
                if (!state.isAir() && state.getHardness(mc.world, checkPos) < 0) {
                    return true; // Found unbreakable block in the way
                }
            }

            current = current.add(step);

            // Stop if we've gone past the target
            if (current.squaredDistanceTo(start) > distance * distance) {
                break;
            }
        }

        return false;
    }

    /**
     * Get the best point to aim at for a block.
     * For blocks above: aim at bottom face
     * For blocks below: aim at top face
     * Otherwise: aim at center
     */
    private Vec3d getTargetPoint(BlockPos blockPos) {
        if (mc.player == null) return Vec3d.ofCenter(blockPos);

        Vec3d eyePos = mc.player.getEyePos();
        Vec3d blockCenter = Vec3d.ofCenter(blockPos);

        double dx = blockCenter.x - eyePos.x;
        double dy = blockCenter.y - eyePos.y;
        double dz = blockCenter.z - eyePos.z;
        double horizontalDist = Math.sqrt(dx * dx + dz * dz);

        // Block is above player and close horizontally - aim at bottom face
        if (dy > 0 && horizontalDist < 1.5) {
            // Aim at the bottom face center (Y - 0.5 from center)
            return new Vec3d(blockCenter.x, blockPos.getY(), blockCenter.z);
        }

        // Block is below player and close horizontally - aim at top face
        if (dy < -1 && horizontalDist < 1.5) {
            // Aim at the top face center (Y + 0.5 from center)
            return new Vec3d(blockCenter.x, blockPos.getY() + 1.0, blockCenter.z);
        }

        // Default: aim at center
        return blockCenter;
    }

    /**
     * Calculate yaw to look at position (based on hypixelcry)
     * Returns absolute yaw angle
     */
    private float getYaw(Vec3d pos) {
        if (mc.player == null) return 0f;
        double diffX = pos.x - mc.player.getX();
        double diffZ = pos.z - mc.player.getZ();
        // atan2(z, x) - 90 gives correct yaw in Minecraft coordinate system
        return (float) Math.toDegrees(Math.atan2(diffZ, diffX)) - 90f;
    }

    /**
     * Calculate pitch to look at position
     * Returns absolute pitch angle
     */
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

    private float wrapDegrees(float degrees) {
        float wrapped = degrees % 360f;
        if (wrapped >= 180f) wrapped -= 360f;
        if (wrapped < -180f) wrapped += 360f;
        return wrapped;
    }

    private boolean isHoldingPickaxe() {
        if (mc.player == null) return false;
        String itemName = mc.player.getMainHandStack().getItem().getName().getString().toLowerCase();
        return itemName.contains("pickaxe");
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (!render.get()) return;

        // Render current target (the block being mined right now)
        if (renderCurrentTarget.get() && currentTarget != null) {
            event.renderer.box(currentTarget, currentTargetSideColor.get(), currentTargetLineColor.get(), shapeMode.get(), 0);
        }

        // Render next mine target (the next block that will be mined)
        if (renderNextTarget.get() && nextMineTarget != null && !nextMineTarget.equals(currentTarget)) {
            event.renderer.box(nextMineTarget, nextTargetSideColor.get(), nextTargetLineColor.get(), shapeMode.get(), 0);

            // Draw line from current target to next target
            if (currentTarget != null) {
                event.renderer.line(
                    currentTarget.getX() + 0.5, currentTarget.getY() + 0.5, currentTarget.getZ() + 0.5,
                    nextMineTarget.getX() + 0.5, nextMineTarget.getY() + 0.5, nextMineTarget.getZ() + 0.5,
                    nextTargetLineColor.get()
                );
            }
        }

        // Render all blocks to mine (optional, disabled by default)
        if (renderBlocksToMine.get()) {
            SettingColor fadedSide = new SettingColor(sideColor.get().r, sideColor.get().g, sideColor.get().b, 40);
            SettingColor fadedLine = new SettingColor(lineColor.get().r, lineColor.get().g, lineColor.get().b, 150);

            for (BlockPos pos : blocksToMine) {
                // Skip blocks already rendered as current or next target
                if (pos.equals(currentTarget) || pos.equals(nextMineTarget)) continue;
                event.renderer.box(pos, fadedSide, fadedLine, shapeMode.get(), 0);
            }
        }

        // Render mining area
        if (useArea.get() && renderArea.get()) {
            int minX = Math.min(pos1.get().getX(), pos2.get().getX());
            int minY = Math.min(pos1.get().getY(), pos2.get().getY());
            int minZ = Math.min(pos1.get().getZ(), pos2.get().getZ());
            int maxX = Math.max(pos1.get().getX(), pos2.get().getX()) + 1;
            int maxY = Math.max(pos1.get().getY(), pos2.get().getY()) + 1;
            int maxZ = Math.max(pos1.get().getZ(), pos2.get().getZ()) + 1;

            event.renderer.box(
                    minX, minY, minZ, maxX, maxY, maxZ,
                    areaSideColor.get(), areaLineColor.get(), shapeMode.get(), 0
            );

            // Render current layer bounds if layer mining is enabled
            if (layerMining.get()) {
                int[] layerBounds = getCurrentLayerBounds();
                if (layerBounds != null) {
                    SettingColor layerSide = new SettingColor(0, 255, 0, 30);
                    SettingColor layerLine = new SettingColor(0, 255, 0, 150);

                    event.renderer.box(
                            minX, layerBounds[0], minZ,
                            maxX, layerBounds[1] + 1, maxZ,
                            layerSide, layerLine, ShapeMode.Both, 0
                    );
                }
            }
        }

        // Render pathfinder path
        if (usePathfinder.get() && renderPath.get() && pathExecutor != null && pathExecutor.isActive()) {
            List<BlockPos> pathToRender = pathExecutor.getRemainingPath();
            if (pathToRender != null && !pathToRender.isEmpty()) {
                SettingColor pathSide = new SettingColor(pathColor.get().r, pathColor.get().g, pathColor.get().b, 30);

                for (int i = 0; i < pathToRender.size(); i++) {
                    BlockPos pos = pathToRender.get(i);

                    // Render path node on TOP of the block (where player walks)
                    // Player stands ON pos, so render at pos.getY() (feet level)
                    double renderY = pos.getY();

                    event.renderer.box(
                            pos.getX() + 0.25, renderY, pos.getZ() + 0.25,
                            pos.getX() + 0.75, renderY + 0.05, pos.getZ() + 0.75,
                            pathSide, pathColor.get(), ShapeMode.Both, 0
                    );

                    // Render line to next node
                    if (i < pathToRender.size() - 1) {
                        BlockPos next = pathToRender.get(i + 1);
                        double nextY = next.getY();

                        event.renderer.line(
                                pos.getX() + 0.5, renderY + 0.05, pos.getZ() + 0.5,
                                next.getX() + 0.5, nextY + 0.05, next.getZ() + 0.5,
                                pathColor.get()
                        );
                    }
                }
            }
        }
    }
}
