package ru.smole.addon.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class TextUtilTest {

    @Test
    void strips_the_digit_colour_codes() {
        assertEquals("[Guild] Smole: pay me",
            TextUtil.uncolored("§7[§aGuild§7] §bSmole§7: §fpay me"));
        assertEquals("dark", TextUtil.uncolored("§0dark"));
        assertEquals("gold", TextUtil.uncolored("§6gold"));
    }

    @Test
    void strips_the_letter_colours_and_the_format_codes_in_either_case() {
        assertEquals("plain", TextUtil.uncolored("§a§l§n§oplain§r"));
        assertEquals("plain", TextUtil.uncolored("§A§L§N§Oplain§R"));
        assertEquals("Smole", TextUtil.uncolored("§x§f§f§0§0§0§0Smole"));
    }

    @Test
    void anything_that_is_not_a_colour_code_survives() {
        // A section sign followed by a non-code character, or by nothing at all, is text.
        assertEquals("§z100§", TextUtil.uncolored("§z100§"));
        assertEquals("$1 wants to teleport", TextUtil.uncolored("$1 wants to teleport"));
        assertEquals(" GG WAVE", TextUtil.uncolored("§f GG WAVE"));
    }
}
