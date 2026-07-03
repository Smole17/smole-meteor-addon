package ru.smole.addon.pathfinder;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PathfindingServiceTest {
    @Test
    void only_latest_generation_is_current() {
        PathfindingService s = new PathfindingService();
        int g1 = s.bumpGeneration();
        int g2 = s.bumpGeneration();
        assertFalse(s.isCurrent(g1));
        assertTrue(s.isCurrent(g2));
        s.shutdown();
    }

    @Test
    void request_stop_sets_flag() {
        PathfindingService s = new PathfindingService();
        assertFalse(s.isStopRequested());
        s.requestStop();
        assertTrue(s.isStopRequested());
        s.shutdown();
    }
}
