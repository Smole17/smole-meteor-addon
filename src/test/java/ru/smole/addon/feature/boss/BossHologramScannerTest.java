package ru.smole.addon.feature.boss;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import ru.smole.addon.feature.boss.BossReading;
import ru.smole.addon.feature.boss.HologramLine;

class BossHologramScannerTest {

    private final BossHologramScanner scanner = new BossHologramScanner();

    @Test
    void pairs_both_lines_carried_by_one_text_display() {
        List<BossReading> readings = scanner.scan(List.of(
                new HologramLine(1, 0, "ЛЕШИЙ", 10, 70, 10),
                new HologramLine(1, 1, "ВРЕМЯ ДО СПАВНА: 00:08:21", 10, 70, 10)
        ));

        assertEquals(List.of(new BossReading("ЛЕШИЙ", 501)), readings);
    }

    @Test
    void pairs_two_stacked_holograms() {
        List<BossReading> readings = scanner.scan(List.of(
                new HologramLine(1, 0, "ЛЕШИЙ", 10, 70.3, 10),
                new HologramLine(2, 0, "ВРЕМЯ ДО СПАВНА: 00:08:21", 10, 70.0, 10)
        ));

        assertEquals(List.of(new BossReading("ЛЕШИЙ", 501)), readings);
    }

    @Test
    void the_name_above_the_countdown_wins_over_the_one_below() {
        List<BossReading> readings = scanner.scan(List.of(
                new HologramLine(1, 0, "ЛЕШИЙ", 10, 70.3, 10),
                new HologramLine(2, 0, "ВРЕМЯ ДО СПАВНА: 00:08:21", 10, 70.0, 10),
                new HologramLine(3, 0, "НАЖМИТЕ ПКМ", 10, 69.7, 10)
        ));

        assertEquals(List.of(new BossReading("ЛЕШИЙ", 501)), readings);
    }

    @Test
    void keeps_neighbouring_holograms_apart() {
        List<BossReading> readings = scanner.scan(List.of(
                new HologramLine(1, 0, "ЛЕШИЙ", 10, 70.3, 10),
                new HologramLine(2, 0, "ВРЕМЯ ДО СПАВНА: 00:08:21", 10, 70.0, 10),
                new HologramLine(3, 0, "КИКИМОРА", 16, 70.3, 10),
                new HologramLine(4, 0, "ВРЕМЯ ДО СПАВНА: 00:41:03", 16, 70.0, 10)
        ));

        assertEquals(2, readings.size());
        assertTrue(readings.contains(new BossReading("ЛЕШИЙ", 501)));
        assertTrue(readings.contains(new BossReading("КИКИМОРА", 2463)));
    }

    @Test
    void a_countdown_too_far_from_any_name_is_dropped() {
        List<BossReading> readings = scanner.scan(List.of(
                new HologramLine(1, 0, "ЛЕШИЙ", 10, 70, 10),
                new HologramLine(2, 0, "ВРЕМЯ ДО СПАВНА: 00:08:21", 40, 70, 40)
        ));

        assertTrue(readings.isEmpty());
    }

    @Test
    void same_entity_pairing_wins_over_a_closer_neighbour() {
        List<BossReading> readings = scanner.scan(List.of(
                new HologramLine(1, 0, "КИКИМОРА", 10, 70.05, 10),
                new HologramLine(2, 0, "ЛЕШИЙ", 10, 70, 10),
                new HologramLine(2, 1, "ВРЕМЯ ДО СПАВНА: 00:08:21", 10, 70, 10)
        ));

        assertEquals(List.of(new BossReading("ЛЕШИЙ", 501)), readings);
    }

    @Test
    void the_closest_countdown_claims_a_contested_name() {
        // Both countdowns sit under the same name line; the nearer one must take it whatever the
        // order the entity list handed them over in.
        List<BossReading> readings = scanner.scan(List.of(
                new HologramLine(1, 0, "ВРЕМЯ ДО СПАВНА: 00:08:21", 10, 69.0, 10),
                new HologramLine(2, 0, "ЛЕШИЙ", 10, 70.0, 10),
                new HologramLine(3, 0, "ВРЕМЯ ДО СПАВНА: 00:41:03", 10, 69.8, 10)
        ));

        assertEquals(List.of(new BossReading("ЛЕШИЙ", 2463)), readings);
    }

    @Test
    void strips_server_formatting_before_matching() {
        List<BossReading> readings = scanner.scan(List.of(
                new HologramLine(1, 0, "§6ЛЕШИЙ󯿿", 10, 70, 10),
                new HologramLine(1, 1, "§7ВРЕМЯ ДО СПАВНА: §e00:08:21", 10, 70, 10)
        ));

        assertEquals(List.of(new BossReading("ЛЕШИЙ", 501)), readings);
    }

    @Test
    void matches_the_wording_whatever_its_case() {
        List<BossReading> readings = scanner.scan(List.of(
                new HologramLine(1, 0, "Леший", 10, 70, 10),
                new HologramLine(1, 1, "Время до спавна: 08:21", 10, 70, 10)
        ));

        assertEquals(List.of(new BossReading("Леший", 501)), readings);
    }

    @Test
    void holograms_without_a_countdown_are_ignored() {
        List<BossReading> readings = scanner.scan(List.of(
                new HologramLine(1, 0, "МАГАЗИН", 10, 70, 10),
                new HologramLine(2, 0, "НАЖМИТЕ ПКМ", 10, 71, 10)
        ));

        assertTrue(readings.isEmpty());
    }

    @Test
    void a_countdown_from_the_hologram_next_door_does_not_claim_a_name() {
        // What put a stranger's 24 seconds on a boss 24 minutes away: the other hologram's own name
        // line was glyphs only and cleaned down to nothing, so its countdown went looking around.
        List<BossReading> readings = scanner.scan(List.of(
                new HologramLine(1, 0, "ЛЕШИЙ", 10, 70.0, 10),
                new HologramLine(2, 0, "󯿿", 11.0, 70.0, 10),
                new HologramLine(3, 0, "ВРЕМЯ ДО СПАВНА: 00:00:24", 11.0, 69.7, 10)
        ));

        assertTrue(readings.isEmpty());
    }

    @Test
    void a_countdown_with_nothing_above_it_is_dropped() {
        List<BossReading> readings = scanner.scan(List.of(
                new HologramLine(1, 0, "ЛЕШИЙ", 10, 70.0, 10),
                new HologramLine(2, 0, "ВРЕМЯ ДО СПАВНА: 00:00:24", 10, 70.0, 10)
        ));

        assertTrue(readings.isEmpty());
    }

    @Test
    void one_display_still_pairs_its_lines_whatever_their_order() {
        List<BossReading> readings = scanner.scan(List.of(
                new HologramLine(1, 0, "ВРЕМЯ ДО СПАВНА: 00:08:21", 10, 70, 10),
                new HologramLine(1, 1, "ЛЕШИЙ", 10, 70, 10)
        ));

        assertEquals(List.of(new BossReading("ЛЕШИЙ", 501)), readings);
    }

    @Test
    void a_countdown_line_is_never_taken_for_a_name() {
        // The permissive default name pattern matches anything, so the scanner has to classify the
        // countdown line first or two timers would pair with each other.
        List<BossReading> readings = scanner.scan(List.of(
                new HologramLine(1, 0, "ВРЕМЯ ДО СПАВНА: 00:08:21", 10, 70.3, 10),
                new HologramLine(2, 0, "ВРЕМЯ ДО СПАВНА: 00:41:03", 10, 70.0, 10)
        ));

        assertTrue(readings.isEmpty());
    }

    @Test
    void pairs_a_countdown_spelled_out_in_words() {
        List<BossReading> readings = scanner.scan(List.of(
                new HologramLine(1, 0, "=============", 10, 70, 10),
                new HologramLine(1, 1, "Каменщик", 10, 70, 10),
                new HologramLine(1, 2, "15 мин. 30 сек.", 10, 70, 10),
                new HologramLine(1, 3, "=============", 10, 70, 10)
        ));

        assertEquals(List.of(new BossReading("Каменщик", 930)), readings);
    }

    @Test
    void pairs_a_worded_countdown_across_stacked_holograms() {
        List<BossReading> readings = scanner.scan(List.of(
                new HologramLine(1, 0, "Каменщик", 10, 70.3, 10),
                new HologramLine(2, 0, "21 мин. 1 сек.", 10, 70.0, 10)
        ));

        assertEquals(List.of(new BossReading("Каменщик", 1261)), readings);
    }

    @Test
    void a_rule_line_never_becomes_the_boss_name() {
        List<BossReading> readings = scanner.scan(List.of(
                new HologramLine(1, 0, "=============", 10, 71.0, 10),
                new HologramLine(2, 0, "Каменщик", 10, 70.3, 10),
                new HologramLine(3, 0, "15 мин. 30 сек.", 10, 70.0, 10)
        ));

        assertEquals(List.of(new BossReading("Каменщик", 930)), readings);
    }
}
