package ru.smole.addon.proxy;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.SortedSet;
import ru.smole.addon.SmoleAddon;

/** {@link ViaProtocolIds} for callers outside this package, plus the versions it can be asked about. */
public final class ViaProtocolIdsBridge {

    private ViaProtocolIdsBridge() {
    }

    public static Optional<ProtocolIds> resolve(int protocolVersion) {
        return ViaProtocolIds.resolve(protocolVersion);
    }

    /** Every protocol version ViaVersion claims to support, newest first; empty without ViaVersion. */
    public static List<Integer> supportedVersions() {
        try {
            Class<?> via = Class.forName("com.viaversion.viaversion.api.Via");
            Class<?> managerClass = Class.forName("com.viaversion.viaversion.api.ViaManager");
            Class<?> protocolManagerClass = Class.forName("com.viaversion.viaversion.api.protocol.ProtocolManager");
            Class<?> versionClass = Class.forName("com.viaversion.viaversion.api.protocol.version.ProtocolVersion");

            Object manager = via.getMethod("getManager").invoke(null);
            Object protocols = managerClass.getMethod("getProtocolManager").invoke(manager);
            SortedSet<?> supported =
                (SortedSet<?>) protocolManagerClass.getMethod("getSupportedVersions").invoke(protocols);

            List<Integer> versions = new ArrayList<>();
            for (Object version : supported) {
                versions.add((Integer) versionClass.getMethod("getVersion").invoke(version));
            }
            return versions;
        } catch (ClassNotFoundException e) {
            return List.of();
        } catch (Exception | LinkageError e) {
            SmoleAddon.LOG.warn("DualClient: ViaVersion would not list its versions", e);
            return List.of();
        }
    }
}
