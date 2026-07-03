package ru.smole.addon.pathfinder;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.world.chunk.ChunkStatus;
import net.minecraft.world.chunk.WorldChunk;

/**
 * Immutable index of loaded {@link WorldChunk} references around a point,
 * captured on the client thread. Holding references (not copies) is cheap; the
 * worker thread reads block states from these chunks and never touches the live
 * world. Reads reflect later main-thread mutations (mining) since the chunk is
 * live — acceptable, and paths are re-validated on apply.
 */
public final class ChunkSnapshot {
    private final Long2ObjectMap<WorldChunk> chunks;
    private final int bottomY, height;

    private ChunkSnapshot(Long2ObjectMap<WorldChunk> chunks, int bottomY, int height) {
        this.chunks = chunks;
        this.bottomY = bottomY;
        this.height = height;
    }

    public static ChunkSnapshot capture(ClientWorld world, BlockPos center, int chunkRadius) {
        Long2ObjectOpenHashMap<WorldChunk> map = new Long2ObjectOpenHashMap<>();
        int ccx = center.getX() >> 4, ccz = center.getZ() >> 4;
        for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
            for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                int cx = ccx + dx, cz = ccz + dz;
                WorldChunk c = world.getChunkManager().getChunk(cx, cz, ChunkStatus.FULL, false);
                if (c != null && !c.isEmpty()) map.put(ChunkPos.toLong(cx, cz), c);
            }
        }
        return new ChunkSnapshot(map, world.getBottomY(), world.getHeight());
    }

    public WorldChunk chunkAt(int chunkX, int chunkZ) {
        return chunks.get(ChunkPos.toLong(chunkX, chunkZ));
    }

    public boolean isChunkLoaded(int chunkX, int chunkZ) {
        return chunks.containsKey(ChunkPos.toLong(chunkX, chunkZ));
    }

    public int getBottomY() { return bottomY; }
    public int getHeight() { return height; }
}
