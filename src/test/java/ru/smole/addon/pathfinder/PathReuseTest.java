package ru.smole.addon.pathfinder;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
}
