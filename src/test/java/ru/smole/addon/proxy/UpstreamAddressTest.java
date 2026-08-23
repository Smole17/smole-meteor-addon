package ru.smole.addon.proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class UpstreamAddressTest {

    private static final String BIND = "0.0.0.0";
    private static final int PORT = 25566;

    @Test
    void the_server_the_player_is_on_wins() {
        assertEquals("hothawk.net", UpstreamAddress.pick("hothawk.net", "", BIND, PORT));
        assertEquals("hothawk.net", UpstreamAddress.pick("hothawk.net", "stale.example.net", BIND, PORT));
        assertEquals("mk.smolex.net:25570",
            UpstreamAddress.pick("mk.smolex.net:25570", "stale.example.net", BIND, PORT));
    }

    @Test
    void off_a_server_the_typed_address_stands() {
        assertEquals("typed.example.net", UpstreamAddress.pick(null, "typed.example.net", BIND, PORT));
        assertEquals("typed.example.net", UpstreamAddress.pick("  ", "typed.example.net", BIND, PORT));
        assertEquals("", UpstreamAddress.pick(null, "", BIND, PORT));
    }

    /** Enabling the module while already playing through the proxy would otherwise aim it at itself. */
    @Test
    void the_proxys_own_address_is_never_taken() {
        assertEquals("typed.example.net", UpstreamAddress.pick("127.0.0.1:25566", "typed.example.net", BIND, PORT));
        assertEquals("typed.example.net", UpstreamAddress.pick("localhost:25566", "typed.example.net", BIND, PORT));
        assertEquals("typed.example.net", UpstreamAddress.pick("0.0.0.0:25566", "typed.example.net", BIND, PORT));
        assertEquals("typed.example.net",
            UpstreamAddress.pick("[::1]:25566", "typed.example.net", BIND, PORT));
        assertEquals("typed.example.net",
            UpstreamAddress.pick("192.168.1.5:25566", "typed.example.net", "192.168.1.5", PORT));
    }

    @Test
    void a_real_server_that_merely_looks_local_is_still_taken() {
        // same host, the port a server actually listens on
        assertEquals("127.0.0.1:25565", UpstreamAddress.pick("127.0.0.1:25565", "typed.example.net", BIND, PORT));
        // the proxy's port, but a host that is not this machine
        assertEquals("hothawk.net:25566", UpstreamAddress.pick("hothawk.net:25566", "typed.example.net", BIND, PORT));
    }
}
