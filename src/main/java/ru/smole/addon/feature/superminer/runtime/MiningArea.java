package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import ru.smole.addon.pathfinder.MovementHelper;

/**
 * Where the mine is, and which horizontal band of it is being worked.
 *
 * <p>Pure geometry over the two corner settings plus one piece of state — the
 * current layer index. It answers questions; it never decides to change band.
 * That decision is {@link LayerPlanner}'s, and keeping the two apart is what
 * makes the dependency graph acyclic: {@link BlockScanner} needs the band bounds
 * to know what to scan, and {@code LayerPlanner} needs the scanner to know
 * whether the band is spent. Both depend on this; neither depends on the other.
 *
 * <p>The corners are read live on every call rather than cached, because a user
 * can drag pos-1/pos-2 mid-session and the next scan must see it.
 */
public final class MiningArea {

    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final MinerSettings cfg;

    private int currentLayerIndex = 0;

    public MiningArea(MinerSettings cfg) {
        this.cfg = cfg;
    }

    // ---------------------------------------------------------------- corners

    public int minX() { return Math.min(cfg.pos1.get().getX(), cfg.pos2.get().getX()); }
    public int minY() { return Math.min(cfg.pos1.get().getY(), cfg.pos2.get().getY()); }
    public int minZ() { return Math.min(cfg.pos1.get().getZ(), cfg.pos2.get().getZ()); }
    public int maxX() { return Math.max(cfg.pos1.get().getX(), cfg.pos2.get().getX()); }
    public int maxY() { return Math.max(cfg.pos1.get().getY(), cfg.pos2.get().getY()); }
    public int maxZ() { return Math.max(cfg.pos1.get().getZ(), cfg.pos2.get().getZ()); }

    // ------------------------------------------------------------------ layer

    public int currentLayerIndex() {
        return currentLayerIndex;
    }

    public void setCurrentLayerIndex(int index) {
        currentLayerIndex = index;
    }

    public int totalLayers() {
        int totalHeight = maxY() - minY() + 1;
        return (int) Math.ceil((double) totalHeight / cfg.layerHeight.get());
    }

    /** {@code {minY, maxY}} of the band being worked, or null when banding is off. */
    public int[] currentLayerBounds() {
        if (!cfg.useArea.get() || !cfg.layerMining.get()) return null;
        int totalLayers = totalLayers();
        if (currentLayerIndex >= totalLayers) currentLayerIndex = totalLayers - 1;
        return layerBounds(currentLayerIndex);
    }

    public int[] layerBounds(int layerIndex) {
        int minY = minY();
        int maxY = maxY();
        int lHeight = cfg.layerHeight.get();

        int layerMinY, layerMaxY;
        if (cfg.topToBottom.get()) {
            layerMaxY = maxY - (layerIndex * lHeight);
            layerMinY = Math.max(minY, layerMaxY - lHeight + 1);
        } else {
            layerMinY = minY + (layerIndex * lHeight);
            layerMaxY = Math.min(maxY, layerMinY + lHeight - 1);
        }
        return new int[]{layerMinY, layerMaxY};
    }

    // ------------------------------------------------------------------- box

    public boolean contains(BlockPos pos) {
        if (!cfg.useArea.get()) return true;
        return pos.getX() >= minX() && pos.getX() <= maxX()
            && pos.getY() >= minY() && pos.getY() <= maxY()
            && pos.getZ() >= minZ() && pos.getZ() <= maxZ();
    }

    public double distanceTo(BlockPos pos) {
        if (!cfg.useArea.get()) return 0;

        int nearestX = MathHelper.clamp(pos.getX(), minX(), maxX());
        int nearestY = MathHelper.clamp(pos.getY(), minY(), maxY());
        int nearestZ = MathHelper.clamp(pos.getZ(), minZ(), maxZ());

        double dx = pos.getX() - nearestX;
        double dy = pos.getY() - nearestY;
        double dz = pos.getZ() - nearestZ;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    public BlockPos center() {
        if (!cfg.useArea.get()) return null;
        int cx = (cfg.pos1.get().getX() + cfg.pos2.get().getX()) / 2;
        int cy = (cfg.pos1.get().getY() + cfg.pos2.get().getY()) / 2;
        int cz = (cfg.pos1.get().getZ() + cfg.pos2.get().getZ()) / 2;
        return new BlockPos(cx, cy, cz);
    }

    /** The nearest cell inside the box the body can actually stand in. */
    public BlockPos findReturnTarget(BlockPos playerPos) {
        if (mc.world == null) return null;

        int minX = minX(), minY = minY(), minZ = minZ();
        int maxX = maxX(), maxY = maxY(), maxZ = maxZ();

        BlockPos nearestValid = null;
        double nearestDist = Double.MAX_VALUE;

        for (int y = minY; y <= maxY; y++) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!MovementHelper.isSafeToStandAt(mc.world, pos)) continue;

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
}
