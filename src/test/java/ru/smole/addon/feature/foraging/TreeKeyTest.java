package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class TreeKeyTest {

    @Test
    void a_position_survives_the_round_trip() {
        long key = TreeKey.pack(7, 64, -3);
        assertEquals(7, TreeKey.x(key));
        assertEquals(64, TreeKey.y(key));
        assertEquals(-3, TreeKey.z(key));
    }

    @Test
    void negative_and_large_coordinates_survive_too() {
        long key = TreeKey.pack(-1_000_000, -64, 30_000_000);
        assertEquals(-1_000_000, TreeKey.x(key));
        assertEquals(-64, TreeKey.y(key));
        assertEquals(30_000_000, TreeKey.z(key));
    }

    @Test
    void packing_matches_minecrafts_block_pos_layout() {
        // BlockPos.asLong(1, 2, 3): x in the top 26 bits, z in the middle 26, y in the low 12.
        long expected = (1L << 38) | (3L << 12) | 2L;
        assertEquals(expected, TreeKey.pack(1, 2, 3));
    }

    @Test
    void offset_moves_one_axis_at_a_time() {
        long key = TreeKey.pack(10, 70, 10);
        assertEquals(TreeKey.pack(11, 70, 10), TreeKey.offset(key, 1, 0, 0));
        assertEquals(TreeKey.pack(10, 69, 10), TreeKey.offset(key, 0, -1, 0));
        assertEquals(TreeKey.pack(10, 70, 9), TreeKey.offset(key, 0, 0, -1));
        assertNotEquals(key, TreeKey.offset(key, 1, 1, 1));
    }
}
