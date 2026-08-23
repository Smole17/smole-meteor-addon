package ru.smole.addon.proxy;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.SortedSet;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.PacketType;
import ru.smole.addon.SmoleAddon;

/**
 * Packet ids for a version this client was not built against.
 *
 * <p>ViaFabricPlus translates a client to whatever the server runs, so the frames the proxy
 * relays for such a pair carry that version's numbers rather than this build's. ViaVersion,
 * which ships inside ViaFabricPlus, knows those numbers and names its packets exactly as
 * Mojang does — {@code minecraft:player_position} against {@code PLAYER_POSITION} — so the
 * bridge is a name lookup and no table of ids per version is written down here.
 *
 * <p>All of it is reflective: the addon has no compile-time dependency on ViaVersion, and a
 * client without it gets an empty answer, which {@link ProxySession} reads as "relay only".
 */
final class ViaProtocolIds {

    /**
     * What the resolver needs of ViaVersion, so a test can answer with a table instead.
     *
     * @return the packet's id in the version this lookup speaks for, or null when that version
     *     has no packet under that name
     */
    @FunctionalInterface
    interface Lookup {
        Integer id(ConnectionProtocol protocol, PacketFlow flow, String name) throws Exception;
    }

    private ViaProtocolIds() {
    }

    /** The ids of {@code protocolVersion}, or empty when ViaVersion cannot answer for it. */
    static Optional<ProtocolIds> resolve(int protocolVersion) {
        Lookup lookup;
        try {
            lookup = viaLookup(protocolVersion);
        } catch (ClassNotFoundException e) {
            SmoleAddon.LOG.info("DualClient: no ViaVersion on this client, the session will only relay");
            return Optional.empty();
        } catch (Exception | LinkageError e) {
            SmoleAddon.LOG.warn("DualClient: ViaVersion did not answer for protocol " + protocolVersion, e);
            return Optional.empty();
        }
        return build(lookup, ProtocolIds.ofRunningVersion());
    }

    /**
     * @param fallback this build's ids, used only where the handshake and login are concerned
     * @return the table, or empty when anything past the login went unanswered
     */
    static Optional<ProtocolIds> build(Lookup lookup, ProtocolIds fallback) {
        Map<ConnectionProtocol, Map<PacketType<?>, Integer>> table = new EnumMap<>(ConnectionProtocol.class);

        for (ProtocolIds.Required required : ProtocolIds.REQUIRED) {
            Integer id;
            try {
                id = lookup.id(required.protocol(), required.type().flow(), viaName(required.type()));
            } catch (Exception e) {
                SmoleAddon.LOG.warn("DualClient: ViaVersion failed on " + required.type().id(), e);
                return Optional.empty();
            }

            if (id == null) {
                // The handshake and the login have not renumbered since 1.20.5, and the login
                // sequence in ProxySession already leans on that. Everything past them decides
                // whether a frame is acted on, and an id guessed there acts on another packet.
                if (required.protocol() != ConnectionProtocol.HANDSHAKING
                    && required.protocol() != ConnectionProtocol.LOGIN) {
                    SmoleAddon.LOG.info("DualClient: ViaVersion has no {} for this version, "
                        + "the session will only relay", required.type().id());
                    return Optional.empty();
                }
                id = fallback.id(required.protocol(), required.type());
            }

            table.computeIfAbsent(required.protocol(), key -> new HashMap<>()).put(required.type(), id);
        }
        return Optional.of(new ProtocolIds(table));
    }

    /** ViaVersion's name for a packet is Mojang's own, in the case an enum constant is written in. */
    static String viaName(PacketType<?> type) {
        return type.id().getPath().toUpperCase(Locale.ROOT);
    }

    /**
     * The packet types of one version, out of the protocol that steps up into it.
     *
     * <p>Direction is the whole trick. A ViaVersion protocol is written older-to-newer, and
     * calls the older side of a clientbound packet "unmapped" and the newer one "mapped" —
     * serverbound, which travels the other way, has it reversed. Asking for the path from the
     * version just below the target fixes which of the two the target is: every step of an
     * upgrade path maps into its own output version.
     */
    private static Lookup viaLookup(int protocolVersion) throws Exception {
        Class<?> via = Class.forName("com.viaversion.viaversion.api.Via");
        Class<?> managerClass = Class.forName("com.viaversion.viaversion.api.ViaManager");
        Class<?> protocolManagerClass = Class.forName("com.viaversion.viaversion.api.protocol.ProtocolManager");
        Class<?> versionClass = Class.forName("com.viaversion.viaversion.api.protocol.version.ProtocolVersion");
        Class<?> pathEntryClass = Class.forName("com.viaversion.viaversion.api.protocol.ProtocolPathEntry");
        Class<?> protocolClass = Class.forName("com.viaversion.viaversion.api.protocol.Protocol");
        Class<?> providerClass =
            Class.forName("com.viaversion.viaversion.api.protocol.packet.provider.PacketTypesProvider");
        Class<?> packetTypeClass = Class.forName("com.viaversion.viaversion.api.protocol.packet.PacketType");
        @SuppressWarnings("unchecked")
        Class<? extends Enum<?>> stateClass =
            (Class<? extends Enum<?>>) Class.forName("com.viaversion.viaversion.api.protocol.packet.State");

        Object manager = via.getMethod("getManager").invoke(null);
        Object protocols = managerClass.getMethod("getProtocolManager").invoke(manager);
        Object target = versionClass.getMethod("getProtocol", int.class).invoke(null, protocolVersion);

        SortedSet<?> supported =
            (SortedSet<?>) protocolManagerClass.getMethod("getSupportedVersions").invoke(protocols);
        @SuppressWarnings({"unchecked", "rawtypes"})
        SortedSet<Object> below = ((SortedSet) supported).headSet(target);
        if (below.isEmpty()) throw new IllegalStateException("no version below protocol " + protocolVersion);

        List<?> path = (List<?>) protocolManagerClass
            .getMethod("getProtocolPath", versionClass, versionClass)
            .invoke(protocols, below.last(), target);
        if (path == null || path.isEmpty()) {
            throw new IllegalStateException("no protocol path into " + protocolVersion);
        }

        Object protocol = pathEntryClass.getMethod("protocol").invoke(path.get(path.size() - 1));
        Object provider = protocolClass.getMethod("getPacketTypesProvider").invoke(protocol);
        var clientbound = providerClass.getMethod("mappedClientboundType", stateClass, String.class);
        var serverbound = providerClass.getMethod("unmappedServerboundType", stateClass, String.class);
        var idOf = packetTypeClass.getMethod("getId");

        return (connectionProtocol, flow, name) -> {
            Object state = state(stateClass, connectionProtocol);
            Object type = (flow == PacketFlow.CLIENTBOUND ? clientbound : serverbound)
                .invoke(provider, state, name);
            return type == null ? null : (Integer) idOf.invoke(type);
        };
    }

    private static Object state(Class<? extends Enum<?>> stateClass, ConnectionProtocol protocol) {
        String name = switch (protocol) {
            case HANDSHAKING -> "HANDSHAKE";
            case STATUS -> "STATUS";
            case LOGIN -> "LOGIN";
            case CONFIGURATION -> "CONFIGURATION";
            case PLAY -> "PLAY";
        };
        for (Object constant : stateClass.getEnumConstants()) {
            if (((Enum<?>) constant).name().equals(name)) return constant;
        }
        throw new IllegalStateException("ViaVersion has no state " + name);
    }
}
