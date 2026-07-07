package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Groups the climbable blocks found by a world scan into vertical ladder
 * columns and picks the nearest one to climb (see LadderAscentPolicy for when
 * the scan runs). A column is a contiguous vertical run of climbable cells at
 * one X/Z — a broken ladder with a missing rung is two columns, so a climb up
 * the lower run correctly ends at the gap instead of assuming the whole shaft
 * is rideable.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes: the caller does
 * the block-state iteration and exclusion bookkeeping, this class only does
 * the geometry.
 */
public final class LadderColumnScan {

    /** One climbable block cell found by the world scan. */
    public record Cell(int x, int y, int z) {}

    /** A contiguous vertical run of climbable cells at one X/Z. */
    public record Column(int x, int z, int baseY, int topY) {}

    private LadderColumnScan() {}

    /** Group cells into contiguous vertical columns (same X/Z, consecutive Y). */
    public static List<Column> group(Collection<Cell> cells) {
        Map<Long, List<Integer>> byXZ = new HashMap<>();
        for (Cell c : cells) {
            byXZ.computeIfAbsent(pack(c.x(), c.z()), k -> new ArrayList<>()).add(c.y());
        }
        List<Column> columns = new ArrayList<>();
        for (Map.Entry<Long, List<Integer>> e : byXZ.entrySet()) {
            List<Integer> ys = e.getValue();
            ys.sort(null);
            int x = unpackX(e.getKey());
            int z = unpackZ(e.getKey());
            int runStart = ys.get(0);
            int prev = ys.get(0);
            for (int i = 1; i < ys.size(); i++) {
                int y = ys.get(i);
                if (y == prev) continue;   // duplicate input cell
                if (y != prev + 1) {       // gap -> close the current run
                    columns.add(new Column(x, z, runStart, prev));
                    runStart = y;
                }
                prev = y;
            }
            columns.add(new Column(x, z, runStart, prev));
        }
        return columns;
    }

    /** Nearest non-excluded column by horizontal distance to (px, pz), or null. */
    public static Column nearest(List<Column> columns, double px, double pz,
                                 Predicate<Column> excluded) {
        Column best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (Column c : columns) {
            if (excluded.test(c)) continue;
            double dx = c.x() + 0.5 - px;
            double dz = c.z() + 0.5 - pz;
            double d = dx * dx + dz * dz;
            if (d < bestDistSq) {
                bestDistSq = d;
                best = c;
            }
        }
        return best;
    }

    private static long pack(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    private static int unpackX(long key) {
        return (int) (key >> 32);
    }

    private static int unpackZ(long key) {
        return (int) key;
    }
}
