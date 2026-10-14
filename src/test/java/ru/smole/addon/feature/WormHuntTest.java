package ru.smole.addon.feature;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;

class WormHuntTest {

    // Name matching

    @Test
    void a_worm_label_matches_through_its_level_prefix_and_health_suffix() {
        assertTrue(WormHunt.nameMatches("[Lv 1] Badlands Worm 3/3♥", "Badlands Worm"));
    }

    @Test
    void colour_codes_inside_the_label_do_not_break_the_match() {
        assertTrue(WormHunt.nameMatches("§7[Lv 1] §cBadlands §cWorm §a3/3§c♥", "Badlands Worm"));
    }

    @Test
    void matching_ignores_case() {
        assertTrue(WormHunt.nameMatches("badlands worm", "Badlands Worm"));
    }

    @Test
    void a_different_mob_does_not_match() {
        assertFalse(WormHunt.nameMatches("[Lv 3] Desert Scorpion 5/5♥", "Badlands Worm"));
    }

    @Test
    void a_blank_needle_matches_nothing() {
        // An empty setting must not turn the module into a plain kill aura.
        assertFalse(WormHunt.nameMatches("[Lv 1] Badlands Worm 3/3♥", ""));
        assertFalse(WormHunt.nameMatches("[Lv 1] Badlands Worm 3/3♥", "   "));
        assertFalse(WormHunt.nameMatches("[Lv 1] Badlands Worm 3/3♥", null));
    }

    @Test
    void missing_text_does_not_match() {
        assertFalse(WormHunt.nameMatches(null, "Badlands Worm"));
        assertFalse(WormHunt.nameMatches("", "Badlands Worm"));
    }

    // Blade slot

    @Test
    void the_first_hotbar_slot_holding_the_blade_is_chosen() {
        List<String> hotbar = Arrays.asList("Diamond Pickaxe", "Iron Sword", "§aWorm Blade", "Bow", "", "", "Worm Blade", "", "");

        assertEquals(2, WormHunt.bladeSlot(hotbar, "Worm Blade"));
    }

    @Test
    void no_blade_in_the_hotbar_reports_minus_one() {
        List<String> hotbar = Arrays.asList("Diamond Pickaxe", "Iron Sword", "", "Bow", "", "", "", "", "");

        assertEquals(-1, WormHunt.bladeSlot(hotbar, "Worm Blade"));
    }

    @Test
    void empty_hotbar_slots_are_skipped_without_error() {
        List<String> hotbar = Arrays.asList(null, "", null, "Worm Blade", "", "", "", "", "");

        assertEquals(3, WormHunt.bladeSlot(hotbar, "Worm Blade"));
    }

    // Hologram geometry

    @Test
    void a_label_hovering_just_over_the_body_belongs_to_it() {
        assertTrue(WormHunt.hologramAbove(0.1, -0.1, 0.3, 0.5));
    }

    @Test
    void a_label_riding_at_the_top_edge_still_belongs_to_it() {
        // Passenger holograms sit a hair under the hitbox top.
        assertTrue(WormHunt.hologramAbove(0.0, 0.0, -0.2, 0.5));
    }

    @Test
    void a_label_off_to_the_side_belongs_to_another_mob() {
        assertFalse(WormHunt.hologramAbove(1.6, 0.0, 0.3, 0.5));
    }

    @Test
    void a_label_far_above_belongs_to_something_else() {
        assertFalse(WormHunt.hologramAbove(0.0, 0.0, 3.5, 0.5));
    }

    @Test
    void a_label_below_the_body_is_not_its_own() {
        assertFalse(WormHunt.hologramAbove(0.0, 0.0, -1.5, 0.5));
    }

    @Test
    void a_wide_body_earns_a_wider_horizontal_window() {
        // A big slime is 2+ blocks across; its label may sit a block off its centre.
        assertTrue(WormHunt.hologramAbove(1.2, 0.0, 0.3, 1.25));
    }
}
