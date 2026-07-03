package ru.smole.addon.pathfinder;

import java.util.Arrays;

/** Min-heap open set keyed by {@link PathNode#fCost} with O(log n) decrease-key
 *  via {@link PathNode#heapPosition}. 1-indexed. */
public final class BinaryHeapOpenSet {
    private PathNode[] items;
    private int size = 0;

    public BinaryHeapOpenSet() { this(1024); }
    public BinaryHeapOpenSet(int initialSize) { items = new PathNode[initialSize]; }

    public boolean isEmpty() { return size == 0; }

    public void add(PathNode node) {
        if (size >= items.length - 1) items = Arrays.copyOf(items, items.length << 1);
        node.heapPosition = ++size;
        items[size] = node;
        relocate(node);
    }

    public void relocate(PathNode node) {
        int index = node.heapPosition;
        int parent = index >>> 1;
        while (index > 1 && node.fCost < items[parent].fCost) {
            PathNode p = items[parent];
            items[index] = p; p.heapPosition = index;
            items[parent] = node; node.heapPosition = parent;
            index = parent; parent = index >>> 1;
        }
    }

    public PathNode poll() {
        PathNode result = items[1];
        result.heapPosition = -1;
        PathNode moved = items[size];
        items[size] = null;
        size--;
        if (size == 0) return result;
        items[1] = moved; moved.heapPosition = 1;
        int index = 1;
        while (true) {
            int left = index << 1, right = left + 1, smallest = index;
            if (left <= size && items[left].fCost < items[smallest].fCost) smallest = left;
            if (right <= size && items[right].fCost < items[smallest].fCost) smallest = right;
            if (smallest == index) break;
            PathNode s = items[smallest];
            items[index] = s; s.heapPosition = index;
            items[smallest] = moved; moved.heapPosition = smallest;
            index = smallest;
        }
        return result;
    }
}
