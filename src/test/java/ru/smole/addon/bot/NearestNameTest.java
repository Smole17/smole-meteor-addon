package ru.smole.addon.bot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class NearestNameTest {

    private static final List<String> MODULES =
        List.of("super-miner", "super-nuker", "auto-totem", "better-mine", "kill-aura");

    @Test
    void a_one_character_typo_still_finds_the_module() {
        assertEquals("super-miner", NearestName.closest("super-minor", MODULES, 3).get(0));
    }

    @Test
    void it_returns_at_most_the_requested_number() {
        assertTrue(NearestName.closest("super", MODULES, 3).size() <= 3);
    }

    @Test
    void an_exact_name_is_its_own_first_suggestion() {
        assertEquals("kill-aura", NearestName.closest("kill-aura", MODULES, 3).get(0));
    }

    @Test
    void case_does_not_matter() {
        assertEquals("auto-totem", NearestName.closest("AUTO-TOTEM", MODULES, 1).get(0));
    }

    @Test
    void nothing_remotely_similar_yields_nothing_rather_than_noise() {
        assertTrue(NearestName.closest("zzzzzzzzzzzzzzz", MODULES, 3).isEmpty());
    }

    @Test
    void empty_inputs_are_safe() {
        assertTrue(NearestName.closest("", MODULES, 3).isEmpty());
        assertTrue(NearestName.closest("x", List.of(), 3).isEmpty());
        assertTrue(NearestName.closest(null, MODULES, 3).isEmpty());
    }
}
