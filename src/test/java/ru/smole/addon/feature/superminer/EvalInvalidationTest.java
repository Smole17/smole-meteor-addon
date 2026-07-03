package ru.smole.addon.feature.superminer;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;
class EvalInvalidationTest {
    @Test
    void eye_move_threshold() {
        assertFalse(EvalInvalidation.eyeMoved(new Vec3d(0,0,0), new Vec3d(0.1,0,0), 0.25));
        assertTrue(EvalInvalidation.eyeMoved(new Vec3d(0,0,0), new Vec3d(0.3,0,0), 0.25));
    }
    @Test
    void neighborhood_is_full_cube() {
        long[] keys = EvalInvalidation.neighborhoodKeys(new BlockPos(0,0,0), 1);
        assertEquals(27, keys.length);
        boolean hasSelf = false;
        for (long k : keys) if (k == BlockPos.asLong(0,0,0)) hasSelf = true;
        assertTrue(hasSelf);
    }
}
