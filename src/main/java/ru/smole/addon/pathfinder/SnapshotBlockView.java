package ru.smole.addon.pathfinder;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;

/**
 * Minimal {@link BlockGetter} over a {@link BlockStateAccessor} so that
 * {@code state.getCollisionShape(view, pos)} and {@code view.raycast(ctx)} run
 * off-thread against the snapshot and return the exact same verdicts as the
 * live world (no block-type substitution). Block entities are not needed by the
 * pathfinder or the mining raycasts, so they return null.
 */
public final class SnapshotBlockView implements BlockGetter {
    private final BlockStateAccessor accessor;
    private final ChunkSnapshot snapshot;

    public SnapshotBlockView(BlockStateAccessor accessor, ChunkSnapshot snapshot) {
        this.accessor = accessor;
        this.snapshot = snapshot;
    }

    @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
    @Override public BlockState getBlockState(BlockPos pos) { return accessor.get(pos.getX(), pos.getY(), pos.getZ()); }
    @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
    @Override public int getHeight() { return snapshot.getHeight(); }
    @Override public int getMinY() { return snapshot.getBottomY(); }
}
