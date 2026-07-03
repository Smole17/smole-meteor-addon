package ru.smole.addon.pathfinder;

/**
 * In-memory {@link PathAccess} for unit tests. Grid is indexed [y][z] as a
 * String whose characters are x. '#' = solid (stand-on + blocks), any other
 * char = passable air. Everything outside the grid is treated as air but its
 * chunk (16x16) reports unloaded only when fully outside the populated area.
 */
public final class GridPathAccess implements PathAccess {
    private final String[][] layers; // [y][z] -> row where char index is x
    private final int sizeY, sizeZ, sizeX;

    public GridPathAccess(String[][] layers) {
        this.layers = layers;
        this.sizeY = layers.length;
        this.sizeZ = layers[0].length;
        this.sizeX = layers[0][0].length();
    }

    private char cell(int x, int y, int z) {
        if (y < 0 || y >= sizeY || z < 0 || z >= sizeZ || x < 0 || x >= sizeX) return ' ';
        return layers[y][z].charAt(x);
    }

    private boolean solid(int x, int y, int z) {
        return cell(x, y, z) == '#';
    }

    @Override
    public boolean isChunkLoaded(int chunkX, int chunkZ) {
        // Populated grid sits in chunk (0,0); anything else is "unloaded".
        return chunkX == 0 && chunkZ == 0;
    }

    @Override
    public boolean canWalkThrough(int x, int y, int z) {
        return !solid(x, y, z);
    }

    @Override
    public boolean canStandOn(int x, int y, int z) {
        return solid(x, y, z);
    }

    @Override
    public boolean canFitAt(int x, int y, int z) {
        return canWalkThrough(x, y, z) && canWalkThrough(x, y + 1, z);
    }

    @Override
    public boolean isSafeToStandAt(int x, int y, int z) {
        return canFitAt(x, y, z) && canStandOn(x, y - 1, z);
    }

    @Override
    public int getFallDistance(int x, int y, int z) {
        int fall = 0;
        int cy = y - 1;
        while (!canStandOn(x, cy, z) && fall < 256) {
            if (!canWalkThrough(x, cy, z)) return Integer.MAX_VALUE;
            fall++;
            cy--;
        }
        return fall;
    }
}
