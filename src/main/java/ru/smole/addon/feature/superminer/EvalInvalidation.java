package ru.smole.addon.feature.superminer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
public final class EvalInvalidation {
    private EvalInvalidation() {}
    public static boolean eyeMoved(Vec3 prev, Vec3 now, double eps) {
        return prev == null || now.distanceToSqr(prev) >= eps * eps;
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
