package ru.smole.addon.proxy;

import java.util.Locale;
import java.util.Set;
import net.minecraft.client.multiplayer.resolver.ServerAddress;

/**
 * Which server a session connects to. The one the player is standing on is the answer the
 * module wants: it is enabled while playing there, and typing that address into the setting
 * as well is one more place for a typo — a typo that only surfaces once two clients have
 * paired and the login is already under way.
 */
final class UpstreamAddress {

    /** Hosts that mean "this machine", whatever the proxy is bound to. */
    private static final Set<String> OWN_HOSTS =
        Set.of("localhost", "127.0.0.1", "0.0.0.0", "::1", "0:0:0:0:0:0:0:1");

    private UpstreamAddress() {
    }

    /**
     * @param current the address of the server this client is on, null or blank off a server
     * @param typed the address in the setting
     * @return the address the proxy should connect to, blank only when neither has one
     */
    static String pick(String current, String typed, String bindAddress, int bindPort) {
        if (current == null || current.isBlank()) return typed;
        return isProxyItself(current, bindAddress, bindPort) ? typed : current;
    }

    /**
     * The module can be enabled from inside a session it is already running, and the current
     * server is then the proxy. Taking that address would aim the proxy at itself, so the
     * setting keeps whatever it had. Host and port must both match: a real server on the
     * loopback and one that merely shares the bind port are both still real servers.
     */
    private static boolean isProxyItself(String current, String bindAddress, int bindPort) {
        ServerAddress parsed = ServerAddress.parseString(current);
        if (parsed.getPort() != bindPort) return false;

        String host = parsed.getHost().toLowerCase(Locale.ROOT);
        return OWN_HOSTS.contains(host) || host.equals(bindAddress.toLowerCase(Locale.ROOT));
    }
}
