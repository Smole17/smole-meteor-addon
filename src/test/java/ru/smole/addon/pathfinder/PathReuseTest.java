package ru.smole.addon.pathfinder;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
class PathReuseTest {
    @Test
    void reuse_when_nothing_changed() {
        assertFalse(PathReuse.shouldRecompute(false, false, false, false));
    }
    @Test
    void recompute_on_any_trigger() {
        assertTrue(PathReuse.shouldRecompute(true, false, false, false));
        assertTrue(PathReuse.shouldRecompute(false, true, false, false));
        assertTrue(PathReuse.shouldRecompute(false, false, true, false));
        assertTrue(PathReuse.shouldRecompute(false, false, false, true));
    }

    // targetChanged must key on the last REQUESTED target, not the last
    // successful one — otherwise an in-flight search for an unchanged target is
    // seen as stale every tick and cancelled before it can complete.
    @Test
    void target_unchanged_while_search_in_flight_for_same_target() {
        BlockPos t = new BlockPos(5, 64, 5);
        // A search has already been issued for t and has not finished (no
        // success recorded yet); the target this tick is still t.
        assertFalse(PathReuse.targetChanged(t, t));
    }
    @Test
    void target_changed_when_no_search_issued_yet() {
        assertTrue(PathReuse.targetChanged(null, new BlockPos(5, 64, 5)));
    }
    @Test
    void target_changed_when_target_differs() {
        assertTrue(PathReuse.targetChanged(new BlockPos(5, 64, 5), new BlockPos(6, 64, 5)));
    }
}
