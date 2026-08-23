package ru.smole.addon.proxy.detached;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.proxy.ProtocolIds;
import ru.smole.addon.proxy.ProtocolIdsCodec;
import ru.smole.addon.proxy.ViaProtocolIdsBridge;

/**
 * Packet ids for versions the child could never work out on its own: it has no
 * ViaFabricPlus, and the pair it relays may well be translated. The parent resolves whatever
 * ViaVersion will answer for and leaves it here, keyed by protocol version.
 */
final class IdTables {

    private static final String NAME = "ids.properties";

    private IdTables() {
    }

    static Path file(Path directory) {
        return directory.resolve(NAME);
    }

    static void write(Path directory, Map<Integer, ProtocolIds> tables) throws IOException {
        Properties properties = new Properties();
        tables.forEach((version, ids) ->
            ProtocolIdsCodec.flatten(ids).forEach((key, id) ->
                properties.setProperty(version + "." + key, Integer.toString(id))));

        Files.createDirectories(directory);
        try (OutputStream out = Files.newOutputStream(file(directory))) {
            properties.store(out, "DualClient packet ids by protocol version");
        }
    }

    static Optional<ProtocolIds> read(Path directory, int protocolVersion) {
        Path path = file(directory);
        if (!Files.isRegularFile(path)) return Optional.empty();

        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(path)) {
            properties.load(in);
        } catch (IOException e) {
            return Optional.empty();
        }

        String prefix = protocolVersion + ".";
        Map<String, Integer> flat = new LinkedHashMap<>();
        for (String name : properties.stringPropertyNames()) {
            if (!name.startsWith(prefix)) continue;
            try {
                flat.put(name.substring(prefix.length()), Integer.parseInt(properties.getProperty(name)));
            } catch (NumberFormatException e) {
                return Optional.empty();
            }
        }
        return flat.isEmpty() ? Optional.empty() : ProtocolIdsCodec.rebuild(flat);
    }

    /** Every version ViaVersion will answer for; empty when this client has no ViaVersion. */
    static Map<Integer, ProtocolIds> resolveEverythingVia() {
        Map<Integer, ProtocolIds> tables = new HashMap<>();
        for (int version : ViaProtocolIdsBridge.supportedVersions()) {
            ViaProtocolIdsBridge.resolve(version).ifPresent(ids -> tables.put(version, ids));
        }
        SmoleAddon.LOG.info("DualClient: {} id tables handed to the detached proxy", tables.size());
        return tables;
    }
}
