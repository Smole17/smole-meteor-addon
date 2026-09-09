package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ru.smole.addon.feature.foraging.ForagingToolPolicy.NONE;

class ForagingToolPolicyTest {

    private static final String MUSHROOM = "Mushroom Axe";
    private static final String AXE = "Axe";

    private static final List<String> HOTBAR = List.of(
        "Stone Axe", "§bMushroom Axe", "Iron Pickaxe", "Diamond Axe", "", "", "", "", "");
    private static final float[] SPEEDS = {4f, 8f, 1f, 8f, 1f, 1f, 1f, 1f, 1f};

    @Test
    void names_match_as_a_colour_stripped_case_insensitive_substring() {
        assertTrue(ForagingToolPolicy.nameMatches("§bMushroom Axe", "mushroom axe"));
        assertTrue(ForagingToolPolicy.nameMatches("Diamond Axe", "Axe"));
        assertTrue(ForagingToolPolicy.nameMatches("Iron Pickaxe", "Axe"));   // substring: the word test is isAxeName
        assertFalse(ForagingToolPolicy.isAxeName("Iron Pickaxe", "Axe"));
        assertTrue(ForagingToolPolicy.isAxeName("Diamond Axe", "Axe"));
        assertFalse(ForagingToolPolicy.nameMatches(null, "Axe"));
        assertFalse(ForagingToolPolicy.nameMatches("Diamond Axe", " "));
    }

    @Test
    void a_mushroom_tree_takes_the_mushroom_axe() {
        assertEquals(1, ForagingToolPolicy.slotFor(TreeKind.MUSHROOM, HOTBAR, SPEEDS, 0, MUSHROOM, AXE));
    }

    @Test
    void a_mushroom_tree_without_the_mushroom_axe_has_no_tool() {
        List<String> hotbar = List.of("Stone Axe", "Diamond Axe", "", "", "", "", "", "", "");
        assertEquals(NONE, ForagingToolPolicy.slotFor(TreeKind.MUSHROOM, hotbar, SPEEDS, 0, MUSHROOM, AXE));
    }

    @Test
    void an_oak_takes_the_fastest_axe_that_is_not_the_mushroom_axe() {
        // slot 1 (Mushroom Axe, 8f) and slot 3 (Diamond Axe, 8f) tie on speed; the mushroom
        // axe is excluded by name, so the diamond axe wins over the stone one.
        assertEquals(3, ForagingToolPolicy.slotFor(TreeKind.OAK, HOTBAR, SPEEDS, 0, MUSHROOM, AXE));
    }

    @Test
    void a_pickaxe_is_not_an_axe_even_though_the_word_is_inside_it() {
        List<String> hotbar = List.of("Iron Pickaxe", "", "", "", "", "", "", "", "");
        float[] speeds = {6f, 1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f};
        assertEquals(NONE, ForagingToolPolicy.slotFor(TreeKind.OAK, hotbar, speeds, 0, MUSHROOM, AXE));
    }

    @Test
    void a_tie_keeps_the_slot_already_held() {
        List<String> hotbar = List.of("Diamond Axe", "Diamond Axe", "", "", "", "", "", "", "");
        float[] speeds = {8f, 8f, 1f, 1f, 1f, 1f, 1f, 1f, 1f};
        assertEquals(1, ForagingToolPolicy.slotFor(TreeKind.BIRCH, hotbar, speeds, 1, MUSHROOM, AXE));
        assertEquals(0, ForagingToolPolicy.slotFor(TreeKind.BIRCH, hotbar, speeds, 0, MUSHROOM, AXE));
        assertEquals(0, ForagingToolPolicy.slotFor(TreeKind.BIRCH, hotbar, speeds, 5, MUSHROOM, AXE));
    }

    @Test
    void no_kind_means_no_tool() {
        assertEquals(NONE, ForagingToolPolicy.slotFor(null, HOTBAR, SPEEDS, 0, MUSHROOM, AXE));
    }
}
