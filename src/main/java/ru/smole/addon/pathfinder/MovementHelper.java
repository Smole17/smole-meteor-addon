package ru.smole.addon.pathfinder;

import net.minecraft.block.AbstractSignBlock;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.ButtonBlock;
import net.minecraft.block.DoorBlock;
import net.minecraft.block.FenceBlock;
import net.minecraft.block.FenceGateBlock;
import net.minecraft.block.PlantBlock;
import net.minecraft.block.PressurePlateBlock;
import net.minecraft.block.SlabBlock;
import net.minecraft.block.StairsBlock;
import net.minecraft.block.TallPlantBlock;
import net.minecraft.block.TrapdoorBlock;
import net.minecraft.block.WallBlock;
import net.minecraft.client.MinecraftClient;
import net.minecraft.fluid.FluidState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

/**
 * Helper methods for movement calculations
 */
public class MovementHelper {
    private static final MinecraftClient mc = MinecraftClient.getInstance();

    /**
     * Check if a block can be walked through (is passable)
     */
    public static boolean canWalkThrough(BlockPos pos) {
        if (mc.world == null) return false;
        return canWalkThrough(mc.world, pos);
    }

    public static boolean canWalkThrough(World world, BlockPos pos) {
        BlockState state = world.getBlockState(pos);
        Block block = state.getBlock();

        // Air is always passable
        if (state.isAir()) return true;

        // Check if block has no collision (most reliable check)
        if (state.getCollisionShape(world, pos).isEmpty()) return true;

        // Flowers, grass, etc are passable
        if (block instanceof PlantBlock) return true;
        if (block instanceof TallPlantBlock) return true;

        // Fire, cobweb, portals are not passable
        if (block == Blocks.FIRE) return false;
        if (block == Blocks.COBWEB) return false;
        if (block == Blocks.END_PORTAL) return false;

        // Open doors/gates are passable
        if (block instanceof DoorBlock) {
            return state.get(DoorBlock.OPEN);
        }
        if (block instanceof FenceGateBlock) {
            return state.get(FenceGateBlock.OPEN);
        }

        // Trapdoors are not passable (unless open and horizontal)
        if (block instanceof TrapdoorBlock) {
            return false;
        }

        // Fluids - only walk through if at surface
        FluidState fluidState = state.getFluidState();
        if (!fluidState.isEmpty()) {
            return false;
        }

        // Signs, buttons, pressure plates are passable
        if (block instanceof AbstractSignBlock) return true;
        if (block instanceof ButtonBlock) return true;
        if (block instanceof PressurePlateBlock) return true;

        // Default: not passable if we got here
        return false;
    }

    /**
     * Check if a block can be stood on (is solid)
     */
    public static boolean canStandOn(BlockPos pos) {
        if (mc.world == null) return false;
        return canStandOn(mc.world, pos);
    }

    public static boolean canStandOn(World world, BlockPos pos) {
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
        if (block instanceof StairsBlock) {
            return true;
        }

        // Default: block is solid if it has collision
        return true;
    }

    /**
     * Check if player can fit at a position (2 blocks tall)
     */
    public static boolean canFitAt(BlockPos pos) {
        if (mc.world == null) return false;
        return canFitAt(mc.world, pos);
    }

    public static boolean canFitAt(World world, BlockPos pos) {
        // Need 2 blocks of clearance for player
        return canWalkThrough(world, pos) && canWalkThrough(world, pos.up());
    }

    /**
     * Check if position is safe to stand at
     */
    public static boolean isSafeToStandAt(BlockPos pos) {
        if (mc.world == null) return false;
        return isSafeToStandAt(mc.world, pos);
    }

    public static boolean isSafeToStandAt(World world, BlockPos pos) {
        // Must be able to fit at position
        if (!canFitAt(world, pos)) return false;

        // Must have solid ground below
        if (!canStandOn(world, pos.down())) return false;

        return true;
    }

    /**
     * Check if we can walk from one position to adjacent position
     */
    public static boolean canWalkTo(BlockPos from, BlockPos to) {
        if (mc.world == null) return false;
        return canWalkTo(mc.world, from, to);
    }

    public static boolean canWalkTo(World world, BlockPos from, BlockPos to) {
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
        if (mc.world == null) return 0;
        return getFallDistance(mc.world, pos);
    }

    public static int getFallDistance(World world, BlockPos pos) {
        int fall = 0;
        BlockPos check = pos.down();
        while (!canStandOn(world, check) && fall < 256) {
            fall++;
            check = check.down();
        }
        return fall;
    }
}
