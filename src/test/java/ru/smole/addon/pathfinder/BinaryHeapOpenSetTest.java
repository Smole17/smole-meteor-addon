package ru.smole.addon.pathfinder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Random;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;

class BinaryHeapOpenSetTest {

    private static PathNode node(int x, double f) {
        PathNode n = new PathNode(x, 0, 0, new BlockPos(0, 0, 0));
        n.fCost = f;
        return n;
    }

    @Test
    void polls_in_ascending_fcost() {
        BinaryHeapOpenSet h = new BinaryHeapOpenSet();
        h.add(node(1, 5)); h.add(node(2, 1)); h.add(node(3, 3));
        assertEquals(1.0, h.poll().fCost);
        assertEquals(3.0, h.poll().fCost);
        assertEquals(5.0, h.poll().fCost);
        assertTrue(h.isEmpty());
    }

    @Test
    void relocate_after_decrease_reorders() {
        BinaryHeapOpenSet h = new BinaryHeapOpenSet();
        PathNode a = node(1, 5), b = node(2, 4);
        h.add(a); h.add(b);
        a.fCost = 1; // decrease key
        h.relocate(a);
        assertEquals(1, h.poll().x); // a now minimal
    }

    @Test
    void matches_priority_queue_on_random_input() {
        Random r = new Random(42);
        BinaryHeapOpenSet h = new BinaryHeapOpenSet();
        PriorityQueue<PathNode> pq = new PriorityQueue<>(Comparator.comparingDouble(n -> n.fCost));
        for (int i = 0; i < 2000; i++) {
            PathNode n = node(i, r.nextInt(1000));
            h.add(n);
            PathNode m = node(i, n.fCost);
            pq.add(m);
        }
        List<Double> fromHeap = new ArrayList<>();
        while (!h.isEmpty()) fromHeap.add(h.poll().fCost);
        List<Double> fromPq = new ArrayList<>();
        while (!pq.isEmpty()) fromPq.add(pq.poll().fCost);
        assertEquals(fromPq, fromHeap); // identical ascending sequence of costs
    }
}
