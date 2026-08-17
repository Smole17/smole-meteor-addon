package ru.smole.addon.pathfinder;

import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Immutable index of loaded {@link LevelChunk} references around a point,
 * captured on the client thread. Holding references (not copies) is cheap; the
 * worker thread reads block states from these chunks and never touches the live
 * world. Reads reflect later main-thread mutations (mining) since the chunk is
 * live — acceptable, and paths are re-validated on apply.
 */
public final class ChunkSnapshot {
    private final Long2ObjectMap<LevelChunk> chunks;
    private final int bottomY, height;

    private ChunkSnapshot(Long2ObjectMap<LevelChunk> chunks, int bottomY, int height) {
        this.chunks = chunks;
        this.bottomY = bottomY;
        this.height = height;
    }

    public static ChunkSnapshot capture(ClientLevel world, BlockPos center, int chunkRadius) {
        Long2ObjectOpenHashMap<LevelChunk> map = new Long2ObjectOpenHashMap<>();
        int ccx = center.getX() >> 4, ccz = center.getZ() >> 4;
        for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
            for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                int cx = ccx + dx, cz = ccz + dz;
                LevelChunk c = world.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
                if (c != null && !c.isEmpty()) map.put(ChunkPos.pack(cx, cz), c);
            }
        }
        return new ChunkSnapshot(map, world.getMinY(), world.getHeight());
    }

    public LevelChunk chunkAt(int chunkX, int chunkZ) {
        return chunks.get(ChunkPos.pack(chunkX, chunkZ));
    }

    public boolean isChunkLoaded(int chunkX, int chunkZ) {
        return chunks.containsKey(ChunkPos.pack(chunkX, chunkZ));
    }

    public int getBottomY() { return bottomY; }
    public int getHeight() { return height; }
}
