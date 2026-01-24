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
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.feature.superminer.ListMode;
import ru.smole.addon.feature.superminer.MineMode;
import ru.smole.addon.feature.superminer.pattern.PatternType;
import ru.smole.addon.feature.superminer.pattern.RotationPattern;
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
            .description("Click = packet-based mining. Hold = simulate holding LMB continuously.")
            .defaultValue(MineMode.Hold)
            .build()
    );

    private final Setting<Boolean> instantBreak = sgGeneral.add(new BoolSetting.Builder()
            .name("instant-break")
            .description("Send START+STOP packets for instant mining (for OpPrison servers).")
            .defaultValue(true)
            .visible(() -> mineMode.get() == MineMode.Click)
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

    private final Setting<Boolean> lockClientRotation = sgGeneral.add(new BoolSetting.Builder()
            .name("lock-client-rotation")
            .description("Prevent client camera movement from interfering with server rotation while mining.")
            .defaultValue(true)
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

    private final Setting<Boolean> onlyInstaMine = sgFilter.add(new BoolSetting.Builder()
            .name("only-insta-mine")
            .description("Only mine blocks that can be broken instantly.")
            .defaultValue(false)
            .build()
    );

    // Render settings
    private final Setting<Boolean> render = sgRender.add(new BoolSetting.Builder()
            .name("render")
            .description("Render the block being mined and area.")
            .defaultValue(true)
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

    // State
    private BlockPos currentTarget;
    private float serverYaw;
    private float serverPitch;
    private float baseYaw;      // Base yaw for pattern rotation
    private float basePitch;    // Base pitch for pattern rotation
    private double patternAngle; // Current angle in the rotation pattern (0-360)
    private boolean attackKeyPressed; // Track if we're holding attack key
    private float lastMiningYaw;   // Last yaw while mining (for restore)
    private float lastMiningPitch; // Last pitch while mining (for restore)
    private final List<BlockPos> blocksToMine = new ArrayList<>();

    // Pathfinder state
    private AStarPathfinder pathfinder;
    private PathExecutor pathExecutor;
    private List<BlockPos> currentPath;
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

    // Static instance for mixin access
    private static SuperMiner INSTANCE;

    public SuperMiner() {
        super(SmoleAddon.CATEGORY, "super-miner", "Mines blocks with realistic head movement pattern like a real player.");
        INSTANCE = this;
    }

    // Client rotation storage for separation from server rotation
    private static float savedClientYaw = 0;
    private static float savedClientPitch = 0;
    private static boolean needsClientRotationRestore = false;

    /**
     * Called by mixin before mouse update to save current client rotation
     */
    public static void saveClientRotation() {
        if (INSTANCE == null || !INSTANCE.isActive()) return;
        if (!INSTANCE.lockClientRotation.get()) return;
        if (INSTANCE.blocksToMine.isEmpty()) return;

        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.player != null) {
            savedClientYaw = mc.player.getYaw();
            savedClientPitch = mc.player.getPitch();
        }
    }

    /**
     * Restore client rotation after Rotations.rotate() changed it
     */
    private void restoreClientRotation() {
        if (!lockClientRotation.get()) return;
        if (blocksToMine.isEmpty()) return;
        if (mc.player == null) return;

        if (needsClientRotationRestore) {
            mc.player.setYaw(savedClientYaw);
            mc.player.setPitch(savedClientPitch);
            needsClientRotationRestore = false;
        }
    }

    /**
     * Mark that client rotation needs to be restored after next Rotations.rotate()
     */
    private void markClientRotationForRestore() {
        if (!lockClientRotation.get()) return;
        if (blocksToMine.isEmpty()) return;
        if (mc.player == null) return;

        savedClientYaw = mc.player.getYaw();
        savedClientPitch = mc.player.getPitch();
        needsClientRotationRestore = true;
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
        patternAngle = 0;
        attackKeyPressed = false;
        blocksToMine.clear();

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
        currentPath = null;
        needsPathRecalculation = true;
        lastPathTarget = null;
        isReturningToArea = false;
        returnTarget = null;
        pathRecalcCooldown = 0;
        failedPathAttempts = 0;
        initialBlocksInRange = 0;
        currentLayerIndex = 0;
        layerStuckCounter = 0;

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
            // Send rotation to server using Meteor's Rotations utility
            Rotations.rotate(lastMiningYaw, lastMiningPitch, 0, null);
        }

        // Stop pathfinder
        if (pathfinder != null) {
            pathfinder.stop();
        }
        if (pathExecutor != null) {
            pathExecutor.stop();
            pathExecutor.releaseAllKeys();
        }
        currentPath = null;


        // Always release all movement keys
        if (mc.options != null) {
            mc.options.jumpKey.setPressed(false);
            mc.options.sneakKey.setPressed(false);
            mc.options.forwardKey.setPressed(false);
            mc.options.backKey.setPressed(false);
            mc.options.leftKey.setPressed(false);
            mc.options.rightKey.setPressed(false);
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
        }

        // Check if player is actively moving (pathfinding or manual)
        boolean isMoving = pathExecutor != null && pathExecutor.isActive();

        // Update rotation pattern
        if (rotate.get()) {
            updateRotation();

            // Save client rotation before server rotation is applied
            markClientRotationForRestore();

            // Send rotation to server (this changes player's yaw/pitch on client too)
            Rotations.rotate(serverYaw, serverPitch, 100, null);

            // Restore client rotation so player can look around freely
            restoreClientRotation();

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

        // Update current target for rendering
        currentTarget = lookingAt;
    }

    /**
     * Handle pathfinding logic
     */
    private void handlePathfinding() {
        if (mc.player == null || blocksToMine.isEmpty()) return;

        Vec3d eyePos = mc.player.getEyePos();
        double rangeSq = range.get() * range.get();
        double miningDistSq = miningDistance.get() * miningDistance.get();

        // Count blocks within mining distance
        int blocksWithinMiningDist = 0;
        boolean hasReachableBlock = false;
        boolean hasBlockWithinMiningDistance = false;

        for (BlockPos block : blocksToMine) {
            Vec3d blockCenter = Vec3d.ofCenter(block);
            double distSq = eyePos.squaredDistanceTo(blockCenter);
            if (distSq <= rangeSq && isBlockReachable(eyePos, blockCenter)) {
                hasReachableBlock = true;
                // Check if block is within preferred mining distance
                if (distSq <= miningDistSq) {
                    hasBlockWithinMiningDistance = true;
                    blocksWithinMiningDist++;
                }
            }
        }

        // If we have reachable blocks within preferred mining distance, just mine them
        if (hasReachableBlock && hasBlockWithinMiningDistance) {
            // Track blocks for minBlocksToMove (only count blocks within mining distance)
            if (initialBlocksInRange == 0) {
                initialBlocksInRange = blocksWithinMiningDist;
            }

            // Check if we've mined enough blocks within mining distance
            double remainingPercent = (blocksWithinMiningDist * 100.0) / Math.max(initialBlocksInRange, 1);
            double thresholdPercent = 100.0 - minBlocksToMove.get();

            // Keep mining if we haven't reached threshold
            if (remainingPercent > thresholdPercent) {
                // Stop pathfinding while mining
                if (pathExecutor != null && pathExecutor.isActive()) {
                    pathExecutor.stop();
                    pathExecutor.releaseAllKeys();
                }
                return;
            }

            // Mined enough, reset and continue to pathfind to next area
            initialBlocksInRange = 0;
            // Don't return - fall through to pathfinding logic
        }

        // If we have reachable blocks but they're NOT within miningDistance, we need to walk closer
        // Don't mine from far away - walk to them first!

        // No blocks within mining distance - need to pathfind to get closer
        BlockPos nearestBlock = blocksToMine.getFirst();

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
                trySimpleMovement(nearestBlock);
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
     */
    private void applyMovementWithSneak(PathExecutor.MovementInput input, boolean needsJump) {
        if (mc.player == null || mc.options == null) return;

        // Apply movement from pathfinder
        pathExecutor.applyMovement(input);

        // Handle sneak
        if (useSneak.get()) {
            // Release sneak when jumping, hold sneak otherwise
            mc.options.sneakKey.setPressed(!needsJump);
        }
    }

    /**
     * Simple movement when pathfinder fails - just walk towards target and jump if needed
     */
    private void trySimpleMovement(BlockPos target) {
        if (mc.player == null || mc.world == null) return;

        BlockPos playerPos = mc.player.getBlockPos();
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
        boolean gapAhead = !ru.smole.addon.pathfinder.MovementHelper.isSafeToStandAt(mc.world, inFront);
        BlockPos twoAhead = inFront.offset(mc.player.getHorizontalFacing());
        boolean canJumpGap = ru.smole.addon.pathfinder.MovementHelper.isSafeToStandAt(mc.world, twoAhead);

        // If there's a gap we can't jump, stop and wait
        if (gapAhead && !canJumpGap) {
            mc.options.forwardKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
            return;
        }

        // Walk forward towards target
        mc.options.forwardKey.setPressed(true);

        // Jump if there's an obstacle or gap in front
        boolean shouldJump = false;
        if (mc.player.isOnGround()) {
            // Jump if block in front (wall)
            if (mc.player.horizontalCollision) {
                shouldJump = true;
            }

            // Jump if gap in front and we can land
            if (gapAhead && canJumpGap) {
                shouldJump = true;
            }

            mc.options.jumpKey.setPressed(shouldJump);
        }

        // Handle sneak
        if (useSneak.get()) {
            mc.options.sneakKey.setPressed(!shouldJump);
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
                currentPath = path;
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
            currentPath = null;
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
                currentPath = null;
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

            currentPath = path;
            pathExecutor.setPath(path);
            lastPathTarget = target;
            needsPathRecalculation = false;
            failedPathAttempts = 0;
            pathRecalcCooldown = 5; // Small cooldown (was 20)
        } else {
            // A* failed to find path
            currentPath = null;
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
     * Get the first reachable block from the list (within range and pitch limits)
     */
    private BlockPos getFirstReachableBlock() {
        if (mc.player == null || blocksToMine.isEmpty()) return null;

        Vec3d eyePos = mc.player.getEyePos();
        double rangeSq = range.get() * range.get();

        for (BlockPos pos : blocksToMine) {
            Vec3d blockCenter = Vec3d.ofCenter(pos);
            double distSq = eyePos.squaredDistanceTo(blockCenter);

            // Must be within range
            if (distSq > rangeSq) continue;

            // Must be reachable (pitch within limits)
            if (!isBlockReachable(eyePos, blockCenter)) continue;

            return pos;
        }

        return null;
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
     * Direct rotation - move directly to target block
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

        float speed = rotationSpeed.get().floatValue();
        serverYaw = lerpAngle(serverYaw, targetYaw, speed);
        serverPitch = lerpAngle(serverPitch, targetPitch, speed);

        // Also update base for when switching patterns
        baseYaw = serverYaw;
        basePitch = serverPitch;
    }

    /**
     * Simple linear interpolation for angles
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

        int minX, minY, minZ, maxX, maxY, maxZ;

        if (useArea.get()) {
            minX = Math.min(pos1.get().getX(), pos2.get().getX());
            minY = Math.min(pos1.get().getY(), pos2.get().getY());
            minZ = Math.min(pos1.get().getZ(), pos2.get().getZ());
            maxX = Math.max(pos1.get().getX(), pos2.get().getX());
            maxY = Math.max(pos1.get().getY(), pos2.get().getY());
            maxZ = Math.max(pos1.get().getZ(), pos2.get().getZ());
        } else {
            int radius = (int) Math.ceil(range.get());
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

                    // Only filter by range if not using area+pathfinder
                    if (!includeAllInArea && distSq > rangeSq) continue;

                    // Check if block is within pitch limits (only for blocks within range)
                    // For distant blocks with pathfinder, we'll check when we get there
                    if (distSq <= rangeSq && !isBlockWithinPitchLimits(eyePos, blockCenter)) continue;

                    // Full reachability check for blocks within mining range (includes raycast)
                    if (distSq <= rangeSq && !isBlockReachable(eyePos, blockCenter)) continue;

                    BlockState state = mc.world.getBlockState(pos);
                    if (state.isAir()) continue;
                    if (state.getHardness(mc.world, pos) < 0) continue;

                    Block block = state.getBlock();
                    if (listMode.get() == ListMode.Whitelist) {
                        if (!whitelist.get().contains(block)) continue;
                    } else if (listMode.get() == ListMode.Blacklist) {
                        if (blacklist.get().contains(block)) continue;
                    }

                    if (onlyInstaMine.get()) {
                        float breakSpeed = state.calcBlockBreakingDelta(mc.player, mc.world, pos);
                        if (breakSpeed < 1.0f) continue;
                    }

                    blocksToMine.add(pos);
                }
            }
        }

        blocksToMine.sort(Comparator.comparingDouble(pos ->
                eyePos.squaredDistanceTo(Vec3d.ofCenter(pos))
        ));
    }

    /**
     * Click mode - sends mining packets directly
     * Uses START_DESTROY_BLOCK and optionally STOP_DESTROY_BLOCK for instant break
     */
    private void mineBlockClick(BlockPos pos) {
        if (mc.player == null || mc.world == null || mc.getNetworkHandler() == null) return;
        if (pos == null) return;

        // STRICT VALIDATION: Only mine if we're actually looking at the block
        if (!isActuallyLookingAt(pos)) {
            return; // Wait for rotation to complete
        }

        Direction direction = getBlockDirection(pos);

        // Send START packet
        mc.getNetworkHandler().sendPacket(new PlayerActionC2SPacket(
                PlayerActionC2SPacket.Action.START_DESTROY_BLOCK, pos, direction));

        // Send STOP packet for instant break (OpPrison servers)
        if (instantBreak.get()) {
            mc.getNetworkHandler().sendPacket(new PlayerActionC2SPacket(
                    PlayerActionC2SPacket.Action.STOP_DESTROY_BLOCK, pos, direction));
        }

        // Swing hand for visual feedback
        mc.player.swingHand(Hand.MAIN_HAND);

        // Visual block breaking effect
        mc.world.setBlockBreakingInfo(mc.player.getId(), pos, 10);
    }

    /**
     * Hold mode - simulates holding LMB continuously.
     * Keeps attack key pressed and mines blocks we're looking at.
     *
     * @param pos The block position we're looking at
     */
    private void mineBlockHold(BlockPos pos) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) return;

        // If there are blocks to mine, keep mining
        if (!blocksToMine.isEmpty()) {
            // Keep attack key pressed - this is the key for Hold mode!
            if (!attackKeyPressed) {
                setAttackKeyPressed(true);
                attackKeyPressed = true;
            }

            // For Hold mode: attack the block we're looking at
            // The key is already pressed, we just need to call attackBlock
            // Use isActuallyLookingAt to ensure we only mine blocks we're really aiming at
            if (pos != null && !mc.world.getBlockState(pos).isAir() && blocksToMine.contains(pos)) {
                if (isActuallyLookingAt(pos)) {
                    Direction direction = getBlockDirection(pos);
                    mc.interactionManager.attackBlock(pos, direction);
                    mc.player.swingHand(Hand.MAIN_HAND);
                }
            }
            // If not looking at valid block, key stays pressed but we don't attack
            // This mimics a player holding LMB while rotating
        } else {
            // No blocks to mine - release
            if (attackKeyPressed) {
                setAttackKeyPressed(false);
                attackKeyPressed = false;
            }
        }
    }

    /**
     * Verify that server rotation is actually pointing at the target block
     * Uses a tighter check than getBlockLookingAt to ensure accuracy
     */
    private boolean isActuallyLookingAt(BlockPos targetPos) {
        if (mc.player == null || mc.world == null) return false;

        Vec3d eyePos = mc.player.getEyePos();
        Vec3d lookVec = getVectorForRotation(serverPitch, serverYaw);

        // Raycast with server rotation
        Vec3d endPos = eyePos.add(lookVec.multiply(range.get()));
        BlockHitResult hitResult = mc.world.raycast(new RaycastContext(
                eyePos,
                endPos,
                RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.NONE,
                mc.player
        ));

        if (hitResult.getType() != HitResult.Type.BLOCK) {
            return false;
        }

        // Check if we hit the exact block we're trying to mine
        return hitResult.getBlockPos().equals(targetPos);
    }

    /**
     * Get the best direction to hit a block from
     */
    private Direction getBlockDirection(BlockPos pos) {
        if (mc.player == null) return Direction.UP;

        Vec3d eyePos = mc.player.getEyePos();
        Vec3d blockCenter = Vec3d.ofCenter(pos);

        double diffX = blockCenter.x - eyePos.x;
        double diffY = blockCenter.y - eyePos.y;
        double diffZ = blockCenter.z - eyePos.z;

        double absX = Math.abs(diffX);
        double absY = Math.abs(diffY);
        double absZ = Math.abs(diffZ);

        if (absY > absX && absY > absZ) {
            return diffY > 0 ? Direction.DOWN : Direction.UP;
        } else if (absX > absZ) {
            return diffX > 0 ? Direction.WEST : Direction.EAST;
        } else {
            return diffZ > 0 ? Direction.NORTH : Direction.SOUTH;
        }
    }


    /**
     * Sets the attack key state - simulates holding/releasing left mouse button
     */
    private void setAttackKeyPressed(boolean pressed) {
        KeyBinding attackKey = mc.options.attackKey;
        attackKey.setPressed(pressed);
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

        // Blocks directly below player - these are reachable if within range
        // Player can look down at blocks under their feet
        if (dy < 0 && dy > -3.0 && horizontalDist < 1.0) {
            // Block is below player and close - always reachable by looking down
            return true;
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
        if (mc.world != null) {
            // Get the block position from blockCenter
            BlockPos targetBlockPos = new BlockPos(
                    (int) Math.floor(blockCenter.x),
                    (int) Math.floor(blockCenter.y),
                    (int) Math.floor(blockCenter.z)
            );

            // Perform raycast from eye to target point
            net.minecraft.world.RaycastContext raycastContext = new net.minecraft.world.RaycastContext(
                    eyePos,
                    targetPoint,
                    net.minecraft.world.RaycastContext.ShapeType.OUTLINE,
                    net.minecraft.world.RaycastContext.FluidHandling.NONE,
                    mc.player
            );

            net.minecraft.util.hit.BlockHitResult hitResult = mc.world.raycast(raycastContext);

            // Check if we hit the target block or something else
            if (hitResult != null && hitResult.getType() == net.minecraft.util.hit.HitResult.Type.BLOCK) {
                BlockPos hitPos = hitResult.getBlockPos();
                // If we hit a different block, the target is not reachable
                if (!hitPos.equals(targetBlockPos)) {
                    return false;
                }
            }
        }

        return true;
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

        // Render current target (bright)
        if (currentTarget != null) {
            event.renderer.box(currentTarget, sideColor.get(), lineColor.get(), shapeMode.get(), 0);
        }

        // Render blocks to mine (more visible than before)
        SettingColor fadedSide = new SettingColor(sideColor.get().r, sideColor.get().g, sideColor.get().b, 40);
        SettingColor fadedLine = new SettingColor(lineColor.get().r, lineColor.get().g, lineColor.get().b, 150);

        int renderCount = 0;
        for (BlockPos pos : blocksToMine) {
            if (renderCount >= 20) break; // Render up to 20 blocks
            if (!pos.equals(currentTarget)) {
                event.renderer.box(pos, fadedSide, fadedLine, shapeMode.get(), 0);
                renderCount++;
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
