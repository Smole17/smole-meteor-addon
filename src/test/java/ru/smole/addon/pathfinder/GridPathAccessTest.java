package ru.smole.addon.pathfinder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GridPathAccessTest {

    // y=1 layer on top of y=0 layer. '#'=solid, ' '=air. Grid is x (cols) by z (rows).
    private GridPathAccess flatFloor() {
        return new GridPathAccess(new String[][]{
                { "###", "###", "###" }, // y=0 floor
                { "   ", "   ", "   " }, // y=1 air
                { "   ", "   ", "   " }, // y=2 air
        });
    }

    @Test
    void solid_is_not_walkthrough_air_is() {
        GridPathAccess g = flatFloor();
        assertFalse(g.canWalkThrough(0, 0, 0));
        assertTrue(g.canWalkThrough(0, 1, 0));
    }

    @Test
    void stand_on_floor_is_safe() {
        GridPathAccess g = flatFloor();
        assertTrue(g.isSafeToStandAt(1, 1, 1)); // feet at y=1, floor at y=0, head at y=2 air
        assertTrue(g.canStandOn(1, 0, 1));
    }

    @Test
    void fall_distance_counts_air_below() {
        GridPathAccess g = new GridPathAccess(new String[][]{
                { "#" }, // y=0 solid
                { " " }, // y=1 air
                { " " }, // y=2 air (feet here)
        });
        assertEquals(1, g.getFallDistance(0, 2, 0)); // from y=2, one air (y=1) then floor y=0
    }

    @Test
    void unloaded_outside_grid() {
        GridPathAccess g = flatFloor();
        assertFalse(g.isChunkLoaded(10, 10));
        assertTrue(g.isChunkLoaded(0, 0));
    }
}
