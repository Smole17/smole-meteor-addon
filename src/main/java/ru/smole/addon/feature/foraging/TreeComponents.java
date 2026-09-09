package ru.smole.addon.feature.foraging;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Groups logs into trees. A tree is a 26-connected component of logs of ONE kind: a dark
 * oak's diagonal branches stay attached to its 2×2 trunk, and an oak leaning on a birch
 * stays two trees. The fill walks the world through the oracle, so a tree whose trunk is
 * in the scan is found whole even when its crown is not.
 *
 * <p>The fill is capped at {@link #MAX_TREE_BLOCKS}: without it a forest whose canopies
 * touch would become one tree and one label would block all of it. Blocks the cap leaves
 * behind seed further trees on the same pass.
 */
public final class TreeComponents {

    public static final int MAX_TREE_BLOCKS = 400;

    public interface KindOracle {
        /** The kind of log at this key, or null for anything that is not a log. */
        TreeKind kindAt(long key);
    }

    /** One tree. {@code keys} is sorted ascending and {@code id} is its first element. */
    public record Tree(long id, TreeKind kind, long[] keys,
                       int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {

        public boolean contains(long key) {
            return Arrays.binarySearch(keys, key) >= 0;
        }

        public int size() {
            return keys.length;
        }

        /** Squared horizontal distance from a point to the nearest log's centre. */
        public double nearestHorizontalDistSq(double x, double z) {
            double best = Double.MAX_VALUE;
            for (long key : keys) {
                double dx = TreeKey.x(key) + 0.5 - x;
                double dz = TreeKey.z(key) + 0.5 - z;
                double d = dx * dx + dz * dz;
                if (d < best) best = d;
            }
            return best;
        }

        /** Squared distance from a point to the nearest log's centre. */
        public double nearestDistSq(double x, double y, double z) {
            double best = Double.MAX_VALUE;
            for (long key : keys) {
                double dx = TreeKey.x(key) + 0.5 - x;
                double dy = TreeKey.y(key) + 0.5 - y;
                double dz = TreeKey.z(key) + 0.5 - z;
                double d = dx * dx + dy * dy + dz * dz;
                if (d < best) best = d;
            }
            return best;
        }
    }

    private TreeComponents() {}

    public static List<Tree> build(Collection<Long> seeds, KindOracle oracle) {
        List<Long> ordered = new ArrayList<>(seeds);
        ordered.sort(null);

        Set<Long> visited = new HashSet<>();
        List<Tree> out = new ArrayList<>();

        for (long seed : ordered) {
            if (visited.contains(seed)) continue;
            TreeKind kind = oracle.kindAt(seed);
            if (kind == null) {
                visited.add(seed);
                continue;
            }
            out.add(fill(seed, kind, oracle, visited));
        }
        return out;
    }

    private static Tree fill(long seed, TreeKind kind, KindOracle oracle, Set<Long> visited) {
        ArrayDeque<Long> queue = new ArrayDeque<>();
        List<Long> members = new ArrayList<>();
        queue.add(seed);
        visited.add(seed);

        while (!queue.isEmpty() && members.size() < MAX_TREE_BLOCKS) {
            long key = queue.poll();
            members.add(key);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) continue;
                        long next = TreeKey.offset(key, dx, dy, dz);
                        if (visited.contains(next)) continue;
                        if (oracle.kindAt(next) != kind) continue;
                        visited.add(next);
                        queue.add(next);
                    }
                }
            }
        }
        // The cap cut the fill short: what is still queued is a log nobody owns yet, and it
        // must be free to seed the next tree rather than sit marked-visited in no tree at all.
        for (long leftover : queue) visited.remove(leftover);

        long[] keys = new long[members.size()];
        for (int i = 0; i < keys.length; i++) keys[i] = members.get(i);
        Arrays.sort(keys);

        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (long key : keys) {
            int x = TreeKey.x(key), y = TreeKey.y(key), z = TreeKey.z(key);
            if (x < minX) minX = x;
            if (y < minY) minY = y;
            if (z < minZ) minZ = z;
            if (x > maxX) maxX = x;
            if (y > maxY) maxY = y;
            if (z > maxZ) maxZ = z;
        }
        return new Tree(keys[0], kind, keys, minX, minY, minZ, maxX, maxY, maxZ);
    }
}
