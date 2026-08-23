package ru.smole.addon.proxy;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.PacketType;

/**
 * A {@link ProtocolIds} as flat text and back, so the detached proxy can be handed the tables
 * its own client resolved through ViaVersion. Keys are {@code <protocol>/<packet>}, both of
 * them the game's own names, so a table can be read by eye next to a packet dump.
 */
public final class ProtocolIdsCodec {

    private ProtocolIdsCodec() {
    }

    public static Map<String, Integer> flatten(ProtocolIds ids) {
        Map<String, Integer> flat = new LinkedHashMap<>();
        for (ProtocolIds.Required required : ProtocolIds.REQUIRED) {
            flat.put(key(required), ids.id(required.protocol(), required.type()));
        }
        return flat;
    }

    /** @return empty when any packet the proxy needs is missing — a partial table is a wrong one */
    public static Optional<ProtocolIds> rebuild(Map<String, Integer> flat) {
        Map<ConnectionProtocol, Map<PacketType<?>, Integer>> table = new EnumMap<>(ConnectionProtocol.class);
        for (ProtocolIds.Required required : ProtocolIds.REQUIRED) {
            Integer id = flat.get(key(required));
            if (id == null) return Optional.empty();
            table.computeIfAbsent(required.protocol(), key -> new HashMap<>()).put(required.type(), id);
        }
        return Optional.of(new ProtocolIds(table));
    }

    public static String key(ProtocolIds.Required required) {
        return required.protocol().id() + "/" + required.type().id();
    }
}
