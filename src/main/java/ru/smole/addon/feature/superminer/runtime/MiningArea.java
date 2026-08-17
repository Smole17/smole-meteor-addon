package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import ru.smole.addon.pathfinder.MovementHelper;

/**
 * Where the mine is.
 *
 * <p>Pure geometry over the two corner settings, and stateless. It used to carry
 * a current-layer index as well, for the layer-mining mode that banded the box
 * horizontally; that mode was cut, and the only vertical bound left is the
 * feet-anchored scan band {@link BlockScanner} applies in every mode.
 *
 * <p>The corners are read live on every call rather than cached, because a user
 * can drag pos-1/pos-2 mid-session and the next scan must see it.
 */
public final class MiningArea {

    private final Minecraft mc = Minecraft.getInstance();
    private final MinerSettings cfg;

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

    // ------------------------------------------------------------------- box

    public boolean contains(BlockPos pos) {
        if (!cfg.useArea.get()) return true;
        return pos.getX() >= minX() && pos.getX() <= maxX()
            && pos.getY() >= minY() && pos.getY() <= maxY()
            && pos.getZ() >= minZ() && pos.getZ() <= maxZ();
    }

    public double distanceTo(BlockPos pos) {
        if (!cfg.useArea.get()) return 0;

        int nearestX = Mth.clamp(pos.getX(), minX(), maxX());
        int nearestY = Mth.clamp(pos.getY(), minY(), maxY());
        int nearestZ = Mth.clamp(pos.getZ(), minZ(), maxZ());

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
        if (mc.level == null) return null;

        int minX = minX(), minY = minY(), minZ = minZ();
        int maxX = maxX(), maxY = maxY(), maxZ = maxZ();

        BlockPos nearestValid = null;
        double nearestDist = Double.MAX_VALUE;

        for (int y = minY; y <= maxY; y++) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!MovementHelper.isSafeToStandAt(mc.level, pos)) continue;

                    double dist = playerPos.distSqr(pos);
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
