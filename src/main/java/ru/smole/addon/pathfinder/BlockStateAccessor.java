package ru.smole.addon.pathfinder;

import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Fast block-state reads over a {@link ChunkSnapshot}, caching the last chunk
 * touched so runs of queries inside one chunk skip the map lookup. Port of
 * MightyMiner's BlockStateAccessor. Outside the snapshot returns air.
 */
public final class BlockStateAccessor {
    private final ChunkSnapshot snapshot;
    private final SnapshotBlockView view;
    private LevelChunk cached;
    private int cachedX = Integer.MIN_VALUE, cachedZ = Integer.MIN_VALUE;
    private final BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();

    public BlockStateAccessor(ChunkSnapshot snapshot) {
        this.snapshot = snapshot;
        this.view = new SnapshotBlockView(this, snapshot);
    }

    public BlockState get(int x, int y, int z) {
        int cx = x >> 4, cz = z >> 4;
        LevelChunk c = cached;
        if (c == null || cx != cachedX || cz != cachedZ) {
            c = snapshot.chunkAt(cx, cz);
            cached = c; cachedX = cx; cachedZ = cz;
        }
        if (c == null) return Blocks.AIR.defaultBlockState();
        return c.getBlockState(mp.set(x, y, z));
    }

    public boolean isChunkLoaded(int chunkX, int chunkZ) { return snapshot.isChunkLoaded(chunkX, chunkZ); }
    public SnapshotBlockView view() { return view; }
    public ChunkSnapshot snapshot() { return snapshot; }
}
