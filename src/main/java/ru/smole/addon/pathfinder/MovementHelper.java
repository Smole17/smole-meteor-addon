package ru.smole.addon.pathfinder;

import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ButtonBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.VegetationBlock;
import net.minecraft.world.level.block.PressurePlateBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

/**
 * Helper methods for movement calculations
 */
public class MovementHelper {
    private static final Minecraft mc = Minecraft.getInstance();

    // Reused per calling thread for getCollisionShape in the accessor-backed
    // (worker) methods below: every solid cell examined during a search would
    // otherwise allocate a fresh immutable BlockPos just to satisfy the shape
    // signature. Thread-local because the main thread also calls these statics.
    // Vanilla getCollisionShape reads the position immediately and never retains
    // it, so reusing a mutable is safe.
    private static final ThreadLocal<BlockPos.MutableBlockPos> SHAPE_POS =
        ThreadLocal.withInitial(BlockPos.MutableBlockPos::new);

    /**
     * Check if a block can be walked through (is passable)
     */
    public static boolean canWalkThrough(BlockPos pos) {
        if (mc.level == null) return false;
        return canWalkThrough(mc.level, pos);
    }

    public static boolean canWalkThrough(Level world, BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        Block block = state.getBlock();

        // Air is always passable
        if (state.isAir()) return true;

        // Hazards FIRST: fire, cobweb, portals, berry bushes, powder snow and
        // source fluids all have empty collision shapes, so they must be
        // rejected before the empty-collision-shape shortcut below — otherwise
        // the pathfinder walks through lava and cobwebs.
        if (block == Blocks.FIRE || block == Blocks.SOUL_FIRE) return false;
        if (block == Blocks.COBWEB) return false;
        if (block == Blocks.END_PORTAL || block == Blocks.NETHER_PORTAL) return false;
        if (block == Blocks.SWEET_BERRY_BUSH) return false;
        if (block == Blocks.POWDER_SNOW) return false;
        if (!state.getFluidState().isEmpty()) return false;

        // No collision -> passable (plants, grass, torches, etc.)
        if (state.getCollisionShape(world, pos).isEmpty()) return true;

        // Flowers, grass, etc are passable
        if (block instanceof VegetationBlock) return true;
        if (block instanceof DoublePlantBlock) return true;

        // Open doors/gates are passable
        if (block instanceof DoorBlock) {
            return state.getValue(DoorBlock.OPEN);
        }
        if (block instanceof FenceGateBlock) {
            return state.getValue(FenceGateBlock.OPEN);
        }

        // Trapdoors are not passable (unless open and horizontal)
        if (block instanceof TrapDoorBlock) {
            return false;
        }

        // Signs, buttons, pressure plates are passable
        if (block instanceof SignBlock) return true;
        if (block instanceof ButtonBlock) return true;
        if (block instanceof PressurePlateBlock) return true;

        // Default: not passable if we got here
        return false;
    }

    /**
     * {@link BlockStateAccessor}-backed mirror of {@link #canWalkThrough(Level, BlockPos)},
     * reading through the cached snapshot accessor instead of the live world.
     */
    public static boolean canWalkThrough(BlockStateAccessor a, int x, int y, int z) {
        BlockState state = a.get(x, y, z);
        Block block = state.getBlock();
        if (state.isAir()) return true;
        if (block == Blocks.FIRE || block == Blocks.SOUL_FIRE) return false;
        if (block == Blocks.COBWEB) return false;
        if (block == Blocks.END_PORTAL || block == Blocks.NETHER_PORTAL) return false;
        if (block == Blocks.SWEET_BERRY_BUSH) return false;
        if (block == Blocks.POWDER_SNOW) return false;
        if (!state.getFluidState().isEmpty()) return false;
        if (state.getCollisionShape(a.view(), SHAPE_POS.get().set(x, y, z)).isEmpty()) return true;
        if (block instanceof VegetationBlock) return true;
        if (block instanceof DoublePlantBlock) return true;
        if (block instanceof DoorBlock) return state.getValue(DoorBlock.OPEN);
        if (block instanceof FenceGateBlock) return state.getValue(FenceGateBlock.OPEN);
        if (block instanceof TrapDoorBlock) return false;
        if (block instanceof SignBlock) return true;
        if (block instanceof ButtonBlock) return true;
        if (block instanceof PressurePlateBlock) return true;
        return false;
    }

    /**
     * {@link BlockStateAccessor}-backed mirror of {@link #canStandOn(Level, BlockPos)},
     * reading through the cached snapshot accessor instead of the live world.
     */
    public static boolean canStandOn(BlockStateAccessor a, int x, int y, int z) {
        BlockState state = a.get(x, y, z);
        Block block = state.getBlock();
        if (state.isAir()) return false;
        if (!state.getFluidState().isEmpty()) return false;
        if (state.getCollisionShape(a.view(), SHAPE_POS.get().set(x, y, z)).isEmpty()) return false;
        if (block instanceof FenceBlock) return true;
        if (block instanceof WallBlock) return true;
        if (block instanceof SlabBlock) return true;
        if (block instanceof StairBlock) return true;
        return true;
    }

    /**
     * Check if a block can be stood on (is solid)
     */
    public static boolean canStandOn(BlockPos pos) {
        if (mc.level == null) return false;
        return canStandOn(mc.level, pos);
    }

    public static boolean canStandOn(Level world, BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        Block block = state.getBlock();

        // Air cannot be stood on
        if (state.isAir()) return false;

        // Fluids cannot be stood on (except for special cases)
        if (!state.getFluidState().isEmpty()) {
            return false;
        }

        // Check if block has collision shape (can be stood on)
        if (state.getCollisionShape(world, pos).isEmpty()) {
            return false;
        }

        // Fences, walls are technically standable but awkward
        if (block instanceof FenceBlock) return true;
        if (block instanceof WallBlock) return true;

        // Slabs (bottom half) are standable
        if (block instanceof SlabBlock) {
            return true;
        }

        // Stairs are standable
        if (block instanceof StairBlock) {
            return true;
        }

        // Default: block is solid if it has collision
        return true;
    }

    /**
     * Check if player can fit at a position (2 blocks tall)
     */
    public static boolean canFitAt(BlockPos pos) {
        if (mc.level == null) return false;
        return canFitAt(mc.level, pos);
    }

    public static boolean canFitAt(Level world, BlockPos pos) {
        // Need 2 blocks of clearance for player
        return canWalkThrough(world, pos) && canWalkThrough(world, pos.above());
    }

    /**
     * Check if position is safe to stand at
     */
    public static boolean isSafeToStandAt(BlockPos pos) {
        if (mc.level == null) return false;
        return isSafeToStandAt(mc.level, pos);
    }

    public static boolean isSafeToStandAt(Level world, BlockPos pos) {
        // Must be able to fit at position
        if (!canFitAt(world, pos)) return false;

        // Must have solid ground below
        if (!canStandOn(world, pos.below())) return false;

        return true;
    }

    /**
     * Check if we can walk from one position to adjacent position
     */
    public static boolean canWalkTo(BlockPos from, BlockPos to) {
        if (mc.level == null) return false;
        return canWalkTo(mc.level, from, to);
    }

    public static boolean canWalkTo(Level world, BlockPos from, BlockPos to) {
        // Target must be safe to stand at
        if (!isSafeToStandAt(world, to)) return false;

        // If moving diagonally, check side blocks too
        int dx = to.getX() - from.getX();
        int dz = to.getZ() - from.getZ();

        if (dx != 0 && dz != 0) {
            // Diagonal movement - check both adjacent blocks
            BlockPos side1 = new BlockPos(from.getX() + dx, from.getY(), from.getZ());
            BlockPos side2 = new BlockPos(from.getX(), from.getY(), from.getZ() + dz);

            if (!canFitAt(world, side1) && !canFitAt(world, side2)) {
                return false;
            }
        }

        return true;
    }

    /**
     * Calculate fall distance from a position
     */
    public static int getFallDistance(BlockPos pos) {
        if (mc.level == null) return 0;
        return getFallDistance(mc.level, pos);
    }

    public static int getFallDistance(Level world, BlockPos pos) {
        int fall = 0;
        BlockPos check = pos.below();
        while (!canStandOn(world, check) && fall < 256) {
            // A block we can neither stand on nor pass through is a hazard or
            // obstruction (lava, fire, cobweb, closed trapdoor...): no landing.
            if (!canWalkThrough(world, check)) return Integer.MAX_VALUE;
            fall++;
            check = check.below();
        }
        return fall;
    }
}
