package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class HologramTreeMatchTest {

    private final Map<Long, TreeKind> world = new HashMap<>();

    private void trunk(TreeKind kind, int x, int z) {
        for (int y = 64; y < 70; y++) world.put(TreeKey.pack(x, y, z), kind);
    }

    private List<TreeComponents.Tree> trees() {
        return TreeComponents.build(world.keySet(), world::get);
    }

    private static HologramTreeMatch.Sighting at(TreeKind kind, double x, double y, double z) {
        return new HologramTreeMatch.Sighting(kind, 50, x, y, z);
    }

    @Test
    void the_label_goes_to_the_nearest_tree_of_its_kind() {
        trunk(TreeKind.BIRCH, 0, 0);
        trunk(TreeKind.BIRCH, 6, 0);

        TreeComponents.Tree hit = HologramTreeMatch.match(at(TreeKind.BIRCH, 5.5, 67, 0.5), trees(), 6.0);

        assertEquals(6, TreeKey.x(hit.id()));
    }

    @Test
    void kind_is_checked_before_distance() {
        trunk(TreeKind.DARK_OAK, 0, 0);       // right under the label
        trunk(TreeKind.MUSHROOM, 4, 0);       // further away, but the label says mushroom

        TreeComponents.Tree hit = HologramTreeMatch.match(at(TreeKind.MUSHROOM, 0.5, 67, 0.5), trees(), 6.0);

        assertEquals(TreeKind.MUSHROOM, hit.kind());
    }

    @Test
    void a_label_beyond_the_radius_matches_nothing() {
        trunk(TreeKind.OAK, 0, 0);

        assertNull(HologramTreeMatch.match(at(TreeKind.OAK, 8.5, 67, 0.5), trees(), 6.0));
    }

    @Test
    void a_label_above_the_crown_still_counts_and_far_above_does_not() {
        trunk(TreeKind.OAK, 0, 0);   // logs at y 64..69, tops out at 70.0

        assertEquals(TreeKind.OAK, HologramTreeMatch.match(at(TreeKind.OAK, 0.5, 73.5, 0.5), trees(), 6.0).kind());
        assertNull(HologramTreeMatch.match(at(TreeKind.OAK, 0.5, 75.0, 0.5), trees(), 6.0));
    }

    @Test
    void a_label_just_under_the_base_counts_and_deep_under_does_not() {
        trunk(TreeKind.OAK, 0, 0);

        assertEquals(TreeKind.OAK, HologramTreeMatch.match(at(TreeKind.OAK, 0.5, 63.5, 0.5), trees(), 6.0).kind());
        assertNull(HologramTreeMatch.match(at(TreeKind.OAK, 0.5, 62.0, 0.5), trees(), 6.0));
    }

    @Test
    void a_label_without_a_kind_matches_nothing() {
        trunk(TreeKind.OAK, 0, 0);

        assertNull(HologramTreeMatch.match(at(null, 0.5, 67, 0.5), trees(), 6.0));
    }
}
