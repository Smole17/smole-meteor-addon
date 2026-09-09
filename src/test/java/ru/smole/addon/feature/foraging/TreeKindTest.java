package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TreeKindTest {

    @Test
    void block_ids_map_to_their_kind() {
        assertEquals(TreeKind.OAK, TreeKind.ofBlockId("minecraft:oak_log"));
        assertEquals(TreeKind.OAK, TreeKind.ofBlockId("minecraft:oak_wood"));
        assertEquals(TreeKind.BIRCH, TreeKind.ofBlockId("minecraft:birch_log"));
        assertEquals(TreeKind.DARK_OAK, TreeKind.ofBlockId("minecraft:dark_oak_log"));
        assertEquals(TreeKind.MUSHROOM, TreeKind.ofBlockId("minecraft:mushroom_stem"));
    }

    @Test
    void leaves_caps_stripped_logs_and_null_are_no_kind() {
        assertNull(TreeKind.ofBlockId("minecraft:oak_leaves"));
        assertNull(TreeKind.ofBlockId("minecraft:red_mushroom_block"));
        assertNull(TreeKind.ofBlockId("minecraft:stripped_oak_log"));
        assertNull(TreeKind.ofBlockId(null));
    }

    @Test
    void words_are_matched_ignoring_case_and_extra_whitespace() {
        assertEquals(TreeKind.DARK_OAK, TreeKind.ofWord("DARK  OAK"));
        assertEquals(TreeKind.DARK_OAK, TreeKind.ofWord(" dark oak "));
        assertEquals(TreeKind.OAK, TreeKind.ofWord("Oak"));
        assertEquals(TreeKind.MUSHROOM, TreeKind.ofWord("mushroom"));
        assertNull(TreeKind.ofWord("spruce"));
        assertNull(TreeKind.ofWord(null));
    }

    @Test
    void only_the_mushroom_kind_is_mushroom() {
        assertTrue(TreeKind.MUSHROOM.mushroom());
        assertFalse(TreeKind.OAK.mushroom());
        assertFalse(TreeKind.BIRCH.mushroom());
        assertFalse(TreeKind.DARK_OAK.mushroom());
    }

    @Test
    void labels_are_the_capitalised_words() {
        assertEquals("Dark Oak", TreeKind.DARK_OAK.label());
        assertEquals("Oak", TreeKind.OAK.label());
    }
}
