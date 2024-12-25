package ru.smole.addon.feature;

import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.world.Nuker;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.utils.render.RenderUtils;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.meteorclient.utils.world.BlockIterator;
import meteordevelopment.meteorclient.utils.world.BlockUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import ru.smole.addon.SmoleAddon;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public class RightNuker extends Module {
    
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgWhitelist = settings.createGroup("Whitelist");
    private final SettingGroup sgRender = settings.createGroup("Render");
    
    // General
    
    private final Setting<Nuker.Shape> shape = sgGeneral.add(new EnumSetting.Builder<Nuker.Shape>()
        .name("shape")
        .description("The shape of nuking algorithm.")
        .defaultValue(Nuker.Shape.Sphere)
        .build()
    );
    
    private final Setting<Nuker.Mode> mode = sgGeneral.add(new EnumSetting.Builder<Nuker.Mode>()
        .name("mode")
        .description("The way the blocks are clicked.")
        .defaultValue(Nuker.Mode.Flatten)
        .build()
    );
    
    private final Setting<Double> range = sgGeneral.add(new DoubleSetting.Builder()
        .name("range")
        .description("The click range.")
        .defaultValue(4)
        .min(0)
        .visible(() -> shape.get() != Nuker.Shape.Cube)
        .build()
    );
    
    private final Setting<Integer> range_up = sgGeneral.add(new IntSetting.Builder()
        .name("up")
        .description("The click range.")
        .defaultValue(1)
        .min(0)
        .visible(() -> shape.get() == Nuker.Shape.Cube)
        .build()
    );
    
    private final Setting<Integer> range_down = sgGeneral.add(new IntSetting.Builder()
        .name("down")
        .description("The click range.")
        .defaultValue(1)
        .min(0)
        .visible(() -> shape.get() == Nuker.Shape.Cube)
        .build()
    );
    
    private final Setting<Integer> range_left = sgGeneral.add(new IntSetting.Builder()
        .name("left")
        .description("The click range.")
        .defaultValue(1)
        .min(0)
        .visible(() -> shape.get() == Nuker.Shape.Cube)
        .build()
    );
    
    private final Setting<Integer> range_right = sgGeneral.add(new IntSetting.Builder()
        .name("right")
        .description("The click range.")
        .defaultValue(1)
        .min(0)
        .visible(() -> shape.get() == Nuker.Shape.Cube)
        .build()
    );
    
    private final Setting<Integer> range_forward = sgGeneral.add(new IntSetting.Builder()
        .name("forward")
        .description("The click range.")
        .defaultValue(1)
        .min(0)
        .visible(() -> shape.get() == Nuker.Shape.Cube)
        .build()
    );
    
    private final Setting<Integer> range_back = sgGeneral.add(new IntSetting.Builder()
        .name("back")
        .description("The click range.")
        .defaultValue(1)
        .min(0)
        .visible(() -> shape.get() == Nuker.Shape.Cube)
        .build()
    );
    
    private final Setting<Integer> delay = sgGeneral.add(new IntSetting.Builder()
        .name("delay")
        .description("Delay in ticks between clicking blocks.")
        .defaultValue(0)
        .build()
    );
    
    private final Setting<Integer> maxBlocksPerTick = sgGeneral.add(new IntSetting.Builder()
        .name("max-blocks-per-tick")
        .description("Maximum blocks to try to click per tick.")
        .defaultValue(1)
        .min(1)
        .sliderRange(1, 6)
        .build()
    );
    
    private final Setting<Nuker.SortMode> sortMode = sgGeneral.add(new EnumSetting.Builder<Nuker.SortMode>()
        .name("sort-mode")
        .description("The blocks you want to click first.")
        .defaultValue(Nuker.SortMode.Closest)
        .build()
    );
    
    private final Setting<Hand> hand = sgGeneral.add(new EnumSetting.Builder<Hand>()
        .name("hand")
        .description("Hand for interacting.")
        .defaultValue(Hand.MAIN_HAND)
        .build()
    );
    
    private final Setting<Boolean> swingHand = sgGeneral.add(new BoolSetting.Builder()
        .name("swing-hand")
        .description("Swing hand client side.")
        .defaultValue(true)
        .build()
    );
    
    private final Setting<Boolean> rotate = sgGeneral.add(new BoolSetting.Builder()
        .name("rotate")
        .description("Rotates server-side to the block being click.")
        .defaultValue(true)
        .build()
    );
    
    // Whitelist and blacklist
    
    private final Setting<Nuker.ListMode> listMode = sgWhitelist.add(new EnumSetting.Builder<Nuker.ListMode>()
        .name("list-mode")
        .description("Selection mode.")
        .defaultValue(Nuker.ListMode.Blacklist)
        .build()
    );
    
    private final Setting<List<Block>> blacklist = sgWhitelist.add(new BlockListSetting.Builder()
        .name("blacklist")
        .description("The blocks you don't want to click.")
        .visible(() -> listMode.get() == Nuker.ListMode.Blacklist)
        .build()
    );
    
    private final Setting<List<Block>> whitelist = sgWhitelist.add(new BlockListSetting.Builder()
        .name("whitelist")
        .description("The blocks you want to click.")
        .visible(() -> listMode.get() == Nuker.ListMode.Whitelist)
        .build()
    );
    
    // Rendering
    
    private final Setting<Boolean> enableRenderBounding = sgRender.add(new BoolSetting.Builder()
        .name("bounding-box")
        .description("Enable clicking bounding box for Cube and Uniform Cube.")
        .defaultValue(true)
        .build()
    );
    
    private final Setting<ShapeMode> shapeModeBox = sgRender.add(new EnumSetting.Builder<ShapeMode>()
        .name("nuke-box-mode")
        .description("How the shape for the bounding box is rendered.")
        .defaultValue(ShapeMode.Both)
        .build()
    );
    
    private final Setting<SettingColor> sideColorBox = sgRender.add(new ColorSetting.Builder()
        .name("side-color")
        .description("The side color of the bounding box.")
        .defaultValue(new SettingColor(16, 106, 144, 100))
        .build()
    );
    
    private final Setting<SettingColor> lineColorBox = sgRender.add(new ColorSetting.Builder()
        .name("line-color")
        .description("The line color of the bounding box.")
        .defaultValue(new SettingColor(16, 106, 144, 255))
        .build()
    );
    
    private final Setting<Boolean> enableRenderBreaking = sgRender.add(new BoolSetting.Builder()
        .name("clicked-blocks")
        .description("Enable rendering bounding box for Cube and Uniform Cube.")
        .defaultValue(true)
        .build()
    );
    
    private final Setting<ShapeMode> shapeModeBreak = sgRender.add(new EnumSetting.Builder<ShapeMode>()
        .name("nuke-block-mode")
        .description("How the shapes for clicked blocks are rendered.")
        .defaultValue(ShapeMode.Both)
        .visible(enableRenderBreaking::get)
        .build()
    );
    
    private final Setting<SettingColor> sideColor = sgRender.add(new ColorSetting.Builder()
        .name("side-color")
        .description("The side color of the target block rendering.")
        .defaultValue(new SettingColor(255, 0, 0, 80))
        .visible(enableRenderBreaking::get)
        .build()
    );
    
    private final Setting<SettingColor> lineColor = sgRender.add(new ColorSetting.Builder()
        .name("line-color")
        .description("The line color of the target block rendering.")
        .defaultValue(new SettingColor(255, 0, 0, 255))
        .visible(enableRenderBreaking::get)
        .build()
    );
    
    private final List<BlockPos> blocks = new ArrayList<>();
    
    private boolean firstBlock;
    private final BlockPos.Mutable lastBlockPos = new BlockPos.Mutable();
    
    private int timer;
    private int noBlockTimer;
    
    private final BlockPos.Mutable pos1 = new BlockPos.Mutable(); // Rendering for cubes
    private final BlockPos.Mutable pos2 = new BlockPos.Mutable();
    int maxh = 0;
    int maxv = 0;
    
    public RightNuker() {
        super(SmoleAddon.CATEGORY, "right-nuker", "Right click on blocks around you.");
    }
    
    @Override
    public void onActivate() {
        firstBlock = true;
        timer = 0;
        noBlockTimer = 0;
    }
    
    @EventHandler
    private void onRender(Render3DEvent event) {
        if (enableRenderBounding.get()) {
            // Render bounding box if cube and should break stuff
            if (shape.get() != Nuker.Shape.Sphere && mode.get() != Nuker.Mode.Smash) {
                int minX = Math.min(pos1.getX(), pos2.getX());
                int minY = Math.min(pos1.getY(), pos2.getY());
                int minZ = Math.min(pos1.getZ(), pos2.getZ());
                int maxX = Math.max(pos1.getX(), pos2.getX());
                int maxY = Math.max(pos1.getY(), pos2.getY());
                int maxZ = Math.max(pos1.getZ(), pos2.getZ());
                event.renderer.box(minX, minY, minZ, maxX, maxY, maxZ, sideColorBox.get(), lineColorBox.get(), shapeModeBox.get(), 0);
            }
        }
    }
    
    @EventHandler
    private void onTickPre(TickEvent.Pre event) {
        // Update timer
        if (timer > 0) {
            timer--;
            return;
        }
        
        // Calculate some stuff
        double pX = mc.player.getX();
        double pY = mc.player.getY();
        double pZ = mc.player.getZ();
        
        double rangeSq = Math.pow(range.get(), 2);
        
        if (shape.get() == Nuker.Shape.UniformCube) range.set((double) Math.round(range.get()));
        
        // Some render stuff
        
        double pX_ = pX;
        double pZ_ = pZ;
        int r = (int) Math.round(range.get());
        
        if (shape.get() == Nuker.Shape.UniformCube) {
            pX_ += 1; // weired position stuff
            pos1.set(pX_ - r, pY - r + 1, pZ - r + 1); // down
            pos2.set(pX_ + r - 1, pY + r, pZ + r); // up
        } else {
            int direction = Math.round((mc.player.getRotationClient().y % 360) / 90);
            direction = Math.floorMod(direction, 4);
            
            // direction == 1
            pos1.set(pX_ - range_forward.get(), Math.ceil(pY) - range_down.get(), pZ_ - range_right.get()); // down
            pos2.set(pX_ + range_back.get() + 1, Math.ceil(pY + range_up.get() + 1), pZ_ + range_left.get() + 1); // up
            
            // Only change me if you want to mess with 3D rotations:
            // I messed with it
            switch (direction) {
                case 0 -> {
                    pZ_ += 1;
                    pX_ += 1;
                    pos1.set(pX_ - (range_right.get() + 1), Math.ceil(pY) - range_down.get(), pZ_ - (range_back.get() + 1)); // down
                    pos2.set(pX_ + range_left.get(), Math.ceil(pY + range_up.get() + 1), pZ_ + range_forward.get()); // up
                }
                case 2 -> {
                    pX_ += 1;
                    pZ_ += 1;
                    pos1.set(pX_ - (range_left.get() + 1), Math.ceil(pY) - range_down.get(), pZ_ - (range_forward.get() + 1)); // down
                    pos2.set(pX_ + range_right.get(), Math.ceil(pY + range_up.get() + 1), pZ_ + range_back.get()); // up
                }
                case 3 -> {
                    pX_ += 1;
                    pos1.set(pX_ - (range_back.get() + 1), Math.ceil(pY) - range_down.get(), pZ_ - range_left.get()); // down
                    pos2.set(pX_ + range_forward.get(), Math.ceil(pY + range_up.get() + 1), pZ_ + range_right.get() + 1); // up
                }
            }
            
            // get largest horizontal
            maxh = 1 + Math.max(Math.max(Math.max(range_back.get(), range_right.get()), range_forward.get()), range_left.get());
            maxv = 1 + Math.max(range_up.get(), range_down.get());
        }
        
        if (mode.get() == Nuker.Mode.Flatten) {
            pos1.setY((int) Math.floor(pY));
        }
        Box box = new Box(pos1.toCenterPos(), pos2.toCenterPos());
        
        // Find blocks to break
        BlockIterator.register(Math.max((int) Math.ceil(range.get() + 1), maxh), Math.max((int) Math.ceil(range.get()), maxv), (blockPos, blockState) -> {
            // Check for air, unbreakable blocks and distance
            switch (shape.get()) {
                case Sphere -> {
                    if (Utils.squaredDistance(pX, pY, pZ, blockPos.getX() + 0.5, blockPos.getY() + 0.5, blockPos.getZ() + 0.5) > rangeSq)
                        return;
                }
                case UniformCube -> {
                    if (chebyshevDist(mc.player.getBlockPos().getX(), mc.player.getBlockPos().getY(), mc.player.getBlockPos().getZ(), blockPos.getX(), blockPos.getY(), blockPos.getZ()) >= range.get())
                        return;
                }
                case Cube -> {
                    if (!box.contains(Vec3d.ofCenter(blockPos))) return;
                }
            }
            
            // Flatten
            if (mode.get() == Nuker.Mode.Flatten && blockPos.getY() < Math.floor(mc.player.getY())) return;
            
            // Smash
            if (mode.get() == Nuker.Mode.Smash && blockState.getHardness(mc.world, blockPos) != 0) return;
            
            // Check whitelist or blacklist
            if (listMode.get() == Nuker.ListMode.Whitelist && !whitelist.get().contains(blockState.getBlock())) return;
            if (listMode.get() == Nuker.ListMode.Blacklist && blacklist.get().contains(blockState.getBlock())) return;
            
            // Add block
            blocks.add(blockPos.toImmutable());
        });
        
        // Break block if found
        BlockIterator.after(() -> {
            // Sort blocks
            if (sortMode.get() == Nuker.SortMode.TopDown)
                blocks.sort(Comparator.comparingDouble(value -> -value.getY()));
            else if (sortMode.get() != Nuker.SortMode.None)
                blocks.sort(Comparator.comparingDouble(value -> Utils.squaredDistance(pX, pY, pZ, value.getX() + 0.5, value.getY() + 0.5, value.getZ() + 0.5) * (sortMode.get() == Nuker.SortMode.Closest ? 1 : -1)));
            
            // Check if some block was found
            if (blocks.isEmpty()) {
                // If no block was found for long enough then set firstBlock flag to true to not wait before breaking another again
                if (noBlockTimer++ >= delay.get()) firstBlock = true;
                return;
            } else {
                noBlockTimer = 0;
            }
            
            // Update timer
            if (!firstBlock && !lastBlockPos.equals(blocks.getFirst())) {
                timer = delay.get();
                
                firstBlock = false;
                lastBlockPos.set(blocks.getFirst());
                
                if (timer > 0) return;
            }
            
            // Break
            int count = 0;
            
            for (BlockPos block : blocks) {
                if (count >= maxBlocksPerTick.get()) break;
                
                if (rotate.get())
                    Rotations.rotate(Rotations.getYaw(block), Rotations.getPitch(block), () -> interactBlock(block));
                else interactBlock(block);
                
                if (enableRenderBreaking.get())
                    RenderUtils.renderTickingBlock(block, sideColor.get(), lineColor.get(), shapeModeBreak.get(), 0, 8, true, false);
                lastBlockPos.set(block);
            }
            
            firstBlock = false;
            
            // Clear current block positions
            blocks.clear();
        });
    }
    
    private void interactBlock(BlockPos blockPos) {
        BlockHitResult blockHitResult = new BlockHitResult(
            Vec3d.ofCenter(blockPos),
            Direction.UP.getOpposite(),
            blockPos,
            false);
        
        BlockUtils.interact(blockHitResult, hand.get(), swingHand.get());
    }
    
    public static int chebyshevDist(int x1, int y1, int z1, int x2, int y2, int z2) {
        // Gets the largest X, Y or Z difference, chebyshev distance
        int dX = Math.abs(x2 - x1);
        int dY = Math.abs(y2 - y1);
        int dZ = Math.abs(z2 - z1);
        return Math.max(Math.max(dX, dY), dZ);
    }
}
