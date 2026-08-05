package ru.smole.addon.bot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

/**
 * Minecraft's own {@code ServerAddress.parse} answers garbage with a private INVALID
 * instance — host {@code server.invalid}, port 25565 — rather than throwing, so a typo
 * reaches the operator as a connection timeout half a minute later instead of as an
 * error. These cases are the reason the parsing happens before MC sees the string.
 */
class ServerTargetTest {

    private static ServerTarget accepted(String raw) {
        Optional<ServerTarget> parsed = ServerTarget.parse(raw);
        assertTrue(parsed.isPresent(), "should be accepted: " + raw);
        return parsed.get();
    }

    @Test
    void a_bare_hostname_takes_the_default_port() {
        ServerTarget target = accepted("play.example.com");
        assertEquals("play.example.com", target.host());
        assertEquals(25565, target.port());
        assertEquals("play.example.com", target.address());
    }

    @Test
    void an_explicit_port_is_kept() {
        ServerTarget target = accepted("play.example.com:25566");
        assertEquals("play.example.com", target.host());
        assertEquals(25566, target.port());
        assertEquals("play.example.com:25566", target.address());
    }

    @Test
    void an_ipv4_address_needs_no_special_case() {
        assertEquals("192.168.1.10", accepted("192.168.1.10").address());
        assertEquals("192.168.1.10:25566", accepted("192.168.1.10:25566").address());
    }

    @Test
    void surrounding_whitespace_is_ignored() {
        assertEquals("play.example.com:25566", accepted("  play.example.com:25566  ").address());
    }

    @Test
    void an_explicit_default_port_collapses_to_the_bare_host() {
        // The two are identical in effect; collapsing them leaves one canonical string
        // to show the operator and to hand to ServerAddress.parse.
        ServerTarget target = accepted("play.example.com:25565");
        assertEquals(25565, target.port());
        assertEquals("play.example.com", target.address());
    }

    @Test
    void the_lowest_and_highest_ports_are_both_reachable() {
        assertEquals(1, accepted("example.com:1").port());
        assertEquals(65535, accepted("example.com:65535").port());
    }

    @Test
    void a_single_label_host_is_fine() {
        // "localhost" and a LAN name have no dot in them.
        assertEquals("localhost", accepted("localhost").address());
    }

    @Test
    void an_underscore_is_allowed_because_srv_style_names_carry_them() {
        assertEquals("my_server.example.com", accepted("my_server.example.com").address());
    }

    @Test
    void nothing_that_is_not_an_address_gets_through() {
        List<String> rejected = List.of(
            "",
            "   ",
            "::1",                  // IPv6, bare — out of scope
            "[::1]:25565",          // IPv6, bracketed — out of scope
            "host:12:34",           // two colons
            "host:",                // colon, no port
            ":25565",               // port, no host
            "host:0",               // port below the range
            "host:65536",           // port above the range
            "host:abc",             // port that is not a number
            "host:-1",              // ditto, and the dash is not a digit
            "a..b",                 // empty label
            "-host.com",            // leading dash (whole host, and first label)
            "host.com-",            // trailing dash (whole host, and last label)
            "a.-b.com",             // a label that starts with a dash
            "a.b-.com",             // a label that ends with a dash
            ".host.com",            // leading dot
            "host.com.",            // trailing dot
            "host name.com",        // space inside
            "host.com/path",        // not a URL
            "https://host.com",     // definitely not a URL
            "a".repeat(254),        // one over the host-length ceiling
            "a".repeat(64) + ".com"); // one over the per-label ceiling

        for (String raw : rejected) {
            assertTrue(ServerTarget.parse(raw).isEmpty(), "should be rejected: " + raw);
        }
    }

    @Test
    void a_null_is_rejected_rather_than_thrown_at_the_caller() {
        // The executor reads a Discord option that may be absent.
        assertTrue(ServerTarget.parse(null).isEmpty());
    }

    @Test
    void a_host_at_the_length_ceiling_is_still_accepted_when_built_from_valid_labels() {
        // The 253 ceiling applies to the whole host, not to any one label (that cap is
        // 63), so reaching it takes several labels: three at the per-label maximum plus
        // a shorter one, joined by dots to land exactly on the total ceiling.
        String host = String.join(".",
            "a".repeat(63), "a".repeat(63), "a".repeat(63), "a".repeat(61));
        assertEquals(253, host.length());
        assertEquals(253, accepted(host).host().length());
    }
}
