package ru.smole.addon.feature.superminer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
public final class EvalInvalidation {
    private EvalInvalidation() {}
    public static boolean eyeMoved(Vec3d prev, Vec3d now, double eps) {
        return prev == null || now.squaredDistanceTo(prev) >= eps * eps;
    }
    public static long[] neighborhoodKeys(BlockPos center, int radius) {
        int side = 2 * radius + 1;
        long[] out = new long[side * side * side];
        int i = 0;
        for (int dx = -radius; dx <= radius; dx++)
            for (int dy = -radius; dy <= radius; dy++)
                for (int dz = -radius; dz <= radius; dz++)
                    out[i++] = BlockPos.asLong(center.getX()+dx, center.getY()+dy, center.getZ()+dz);
        return out;
    }
}
