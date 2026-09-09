package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TreeComponentsTest {

    private final Map<Long, TreeKind> world = new HashMap<>();

    private void log(TreeKind kind, int x, int y, int z) {
        world.put(TreeKey.pack(x, y, z), kind);
    }

    private TreeComponents.KindOracle oracle() {
        return world::get;
    }

    @Test
    void a_trunk_is_one_tree_with_its_lowest_key_as_id_and_sorted_keys() {
        for (int y = 64; y < 70; y++) log(TreeKind.OAK, 0, y, 0);

        List<TreeComponents.Tree> trees = TreeComponents.build(world.keySet(), oracle());

        assertEquals(1, trees.size());
        TreeComponents.Tree tree = trees.getFirst();
        assertEquals(6, tree.size());
        assertEquals(TreeKind.OAK, tree.kind());
        assertEquals(tree.keys()[0], tree.id());
        for (int i = 1; i < tree.keys().length; i++) assertTrue(tree.keys()[i - 1] < tree.keys()[i]);
        assertEquals(64, tree.minY());
        assertEquals(69, tree.maxY());
        assertTrue(tree.contains(TreeKey.pack(0, 66, 0)));
        assertFalse(tree.contains(TreeKey.pack(1, 66, 0)));
    }

    @Test
    void a_diagonal_branch_stays_attached_to_its_trunk() {
        for (int y = 64; y < 68; y++) log(TreeKind.DARK_OAK, 0, y, 0);
        log(TreeKind.DARK_OAK, 1, 68, 1);   // diagonal in x, y and z at once
        log(TreeKind.DARK_OAK, 2, 69, 2);

        List<TreeComponents.Tree> trees = TreeComponents.build(world.keySet(), oracle());

        assertEquals(1, trees.size());
        assertEquals(6, trees.getFirst().size());
    }

    @Test
    void two_trunks_two_blocks_apart_are_two_trees() {
        for (int y = 64; y < 68; y++) log(TreeKind.BIRCH, 0, y, 0);
        for (int y = 64; y < 68; y++) log(TreeKind.BIRCH, 3, y, 0);

        List<TreeComponents.Tree> trees = TreeComponents.build(world.keySet(), oracle());

        assertEquals(2, trees.size());
    }

    @Test
    void touching_logs_of_different_kinds_are_different_trees() {
        for (int y = 64; y < 68; y++) log(TreeKind.OAK, 0, y, 0);
        for (int y = 64; y < 68; y++) log(TreeKind.BIRCH, 1, y, 0);

        List<TreeComponents.Tree> trees = TreeComponents.build(world.keySet(), oracle());

        assertEquals(2, trees.size());
    }

    @Test
    void the_fill_reaches_logs_that_were_not_seeds() {
        for (int y = 64; y < 70; y++) log(TreeKind.OAK, 0, y, 0);

        List<TreeComponents.Tree> trees = TreeComponents.build(List.of(TreeKey.pack(0, 64, 0)), oracle());

        assertEquals(1, trees.size());
        assertEquals(6, trees.getFirst().size());
    }

    @Test
    void seeds_that_are_not_logs_produce_nothing() {
        List<TreeComponents.Tree> trees = TreeComponents.build(List.of(TreeKey.pack(0, 64, 0)), oracle());

        assertTrue(trees.isEmpty());
    }

    @Test
    void the_id_does_not_depend_on_seed_order() {
        for (int y = 64; y < 68; y++) log(TreeKind.OAK, 0, y, 0);
        long fromTop = TreeComponents.build(List.of(TreeKey.pack(0, 67, 0)), oracle()).getFirst().id();
        long fromBottom = TreeComponents.build(List.of(TreeKey.pack(0, 64, 0)), oracle()).getFirst().id();

        assertEquals(fromBottom, fromTop);
    }

    @Test
    void a_component_is_capped_and_the_rest_becomes_more_trees() {
        for (int x = 0; x < TreeComponents.MAX_TREE_BLOCKS + 50; x++) log(TreeKind.OAK, x, 64, 0);

        List<TreeComponents.Tree> trees = TreeComponents.build(world.keySet(), oracle());

        int total = 0;
        for (TreeComponents.Tree tree : trees) {
            assertTrue(tree.size() <= TreeComponents.MAX_TREE_BLOCKS);
            total += tree.size();
        }
        assertEquals(TreeComponents.MAX_TREE_BLOCKS + 50, total);
        assertTrue(trees.size() >= 2);
    }

    @Test
    void nearest_distances_are_measured_to_block_centres() {
        log(TreeKind.OAK, 0, 64, 0);
        log(TreeKind.OAK, 0, 65, 0);
        TreeComponents.Tree tree = TreeComponents.build(world.keySet(), oracle()).getFirst();

        assertEquals(0.0, tree.nearestHorizontalDistSq(0.5, 0.5), 1e-9);
        assertEquals(4.0, tree.nearestHorizontalDistSq(2.5, 0.5), 1e-9);
        assertEquals(1.0, tree.nearestDistSq(0.5, 66.5, 0.5), 1e-9);
    }
}
