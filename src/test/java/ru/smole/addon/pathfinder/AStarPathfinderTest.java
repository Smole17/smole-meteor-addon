package ru.smole.addon.pathfinder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

class AStarPathfinderTest {

    private static String[][] openField(int sx, int sz) {
        String floor = repeat('#', sx);
        String air = repeat(' ', sx);
        String[] y0 = new String[sz], y1 = new String[sz], y2 = new String[sz];
        for (int z = 0; z < sz; z++) { y0[z] = floor; y1[z] = air; y2[z] = air; }
        return new String[][]{ y0, y1, y2 };
    }

    private static String repeat(char c, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append(c);
        return b.toString();
    }

    @Test
    void straight_line_on_open_floor() {
        GridPathAccess g = new GridPathAccess(openField(8, 3));
        AStarPathfinder pf = new AStarPathfinder(10000, 3, true, true);
        List<BlockPos> path = pf.findPath(g, new BlockPos(0, 1, 1), new BlockPos(6, 1, 1));
        assertNotNull(path);
        assertEquals(new BlockPos(0, 1, 1), path.get(0));
        assertEquals(new BlockPos(6, 1, 1), path.get(path.size() - 1));
    }

    @Test
    void routes_around_a_wall() {
        String[][] grid = openField(6, 5);
        // wall of solid at x=3 for z=0..3 in the walk layer (y=1), leaving a gap at z=4
        for (int z = 0; z <= 3; z++) {
            grid[1][z] = setChar(grid[1][z], 3, '#');
            grid[2][z] = setChar(grid[2][z], 3, '#');
        }
        GridPathAccess g = new GridPathAccess(grid);
        AStarPathfinder pf = new AStarPathfinder(10000, 3, true, true);
        List<BlockPos> path = pf.findPath(g, new BlockPos(0, 1, 1), new BlockPos(5, 1, 1));
        assertNotNull(path);
        // must detour through the z=4 gap (no cell with x==3 && z<=3)
        assertTrue(path.stream().noneMatch(p -> p.getX() == 3 && p.getZ() <= 3));
    }

    @Test
    void unreachable_goal_returns_closest_partial_or_null() {
        // Goal fully walled off; expect either null or a partial path that does
        // not reach the goal (closest-node fallback), never a path to the goal.
        String[][] grid = openField(6, 3);
        for (int z = 0; z < 3; z++) {
            grid[1][z] = setChar(grid[1][z], 4, '#');
            grid[2][z] = setChar(grid[2][z], 4, '#');
        }
        GridPathAccess g = new GridPathAccess(grid);
        AStarPathfinder pf = new AStarPathfinder(10000, 3, true, true);
        List<BlockPos> path = pf.findPath(g, new BlockPos(0, 1, 1), new BlockPos(5, 1, 1));
        if (path != null) {
            assertTrue(path.get(path.size() - 1).getX() < 4);
        }
    }

    private static String setChar(String s, int i, char c) {
        char[] a = s.toCharArray();
        a[i] = c;
        return new String(a);
    }
}
