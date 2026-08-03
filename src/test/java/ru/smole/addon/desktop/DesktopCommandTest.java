package ru.smole.addon.desktop;

import java.util.List;

import org.junit.jupiter.api.Test;

import ru.smole.addon.desktop.DesktopCommand.Os;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DesktopCommandTest {

    @Test
    void detects_the_three_platforms_and_gives_up_on_anything_else() {
        assertEquals(Os.MAC, DesktopCommand.detect("Mac OS X"));
        assertEquals(Os.WINDOWS, DesktopCommand.detect("Windows 11"));
        assertEquals(Os.LINUX, DesktopCommand.detect("Linux"));
        assertEquals(Os.UNKNOWN, DesktopCommand.detect("SunOS"));
        assertEquals(Os.UNKNOWN, DesktopCommand.detect(null));
    }

    @Test
    void sanitize_drops_every_character_that_could_close_a_string_literal() {
        // There is no shell on any path, so this is not about shell injection: osascript
        // parses its argument as AppleScript and powershell parses its own as PowerShell,
        // and a quote, backslash, newline or semicolon escapes the literal it sits in.
        assertEquals("ok", DesktopCommand.sanitize("o\"k"));
        assertEquals("ok", DesktopCommand.sanitize("o'k"));
        assertEquals("ok", DesktopCommand.sanitize("o\\k"));
        assertEquals("ok", DesktopCommand.sanitize("o\nk"));
        assertEquals("ok", DesktopCommand.sanitize("o;k"));
        assertEquals("", DesktopCommand.sanitize(null));
    }

    @Test
    void sanitize_keeps_what_a_failsafe_body_is_actually_made_of() {
        // FailsafeType.label() + " — " + FailsafeReaction. The em dash must survive.
        assertEquals("forced rotation — Pause",
            DesktopCommand.sanitize("forced rotation — Pause"));
        assertEquals("player nearby — AlertOnly",
            DesktopCommand.sanitize("player nearby — AlertOnly"));
    }

    @Test
    void sanitize_caps_the_body() {
        assertEquals(200, DesktopCommand.sanitize("a".repeat(500)).length());
    }

    @Test
    void mac_puts_the_whole_applescript_in_one_argument() {
        List<String> argv = DesktopCommand.argv(Os.MAC, "SuperMiner failsafe", "teleport");
        assertEquals(3, argv.size());
        assertEquals("osascript", argv.get(0));
        assertEquals("-e", argv.get(1));
        assertEquals("display notification \"teleport\""
            + " with title \"SuperMiner failsafe\""
            + " sound name \"Sosumi\"", argv.get(2));
    }

    @Test
    void windows_runs_powershell_without_a_profile_and_plays_a_sound() {
        List<String> argv = DesktopCommand.argv(Os.WINDOWS, "SuperMiner failsafe", "teleport");
        assertEquals("powershell", argv.get(0));
        // A user profile can print into the pipe or just make the spawn slow.
        assertTrue(argv.contains("-NoProfile"), "must not load a user profile");
        assertTrue(argv.contains("-Command"), "the script is passed inline, not as a file");
        String script = argv.get(argv.size() - 1);
        assertTrue(script.contains("SystemSounds"), "the sound is the whole point");
        assertTrue(script.contains("ShowBalloonTip"));
        assertTrue(script.contains("'teleport'"));
        assertTrue(script.contains("'SuperMiner failsafe'"));
    }

    @Test
    void linux_asks_for_critical_urgency() {
        List<String> argv = DesktopCommand.argv(Os.LINUX, "SuperMiner failsafe", "teleport");
        assertEquals(List.of("notify-send", "-u", "critical", "SuperMiner failsafe", "teleport"),
            argv);
    }

    @Test
    void an_unknown_platform_yields_nothing_to_run() {
        assertTrue(DesktopCommand.argv(Os.UNKNOWN, "SuperMiner failsafe", "teleport").isEmpty());
    }
}
