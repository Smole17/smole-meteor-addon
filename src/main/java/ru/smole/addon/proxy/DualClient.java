package ru.smole.addon.proxy;

import java.io.IOException;
import java.nio.file.Path;
import meteordevelopment.meteorclient.events.meteor.KeyInputEvent;
import meteordevelopment.meteorclient.events.meteor.MouseClickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.KeybindSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.misc.Keybind;
import meteordevelopment.meteorclient.utils.misc.input.KeyAction;
import meteordevelopment.orbit.EventHandler;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.multiplayer.ServerData;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.proxy.detached.DetachedProxy;

/**
 * Two clients on one account, without a second application: the module owns a listener the
 * clients connect to, and one upstream connection they share.
 *
 * <p>The listener's life is the module's, not the world's. Enable it on the server you want
 * the pair to play, leave that server, and join the bind address — the module takes the
 * address from the server it was enabled on, this client becomes the primary, and the second
 * client joins after it.
 */
public class DualClient extends Module {

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<String> serverAddress = sgGeneral.add(new StringSetting.Builder()
        .name("server-address")
        .description("Address of the real server: host or host:port. SRV records are resolved. "
            + "Filled in from the server you are on when the module is enabled there.")
        .defaultValue("")
        .build()
    );

    private final Setting<String> bindAddress = sgGeneral.add(new StringSetting.Builder()
        .name("bind-address")
        .description("Interface the proxy listens on. 0.0.0.0 is also reachable from a second device on the network.")
        .defaultValue("0.0.0.0")
        .build()
    );

    private final Setting<Integer> bindPort = sgGeneral.add(new IntSetting.Builder()
        .name("bind-port")
        .description("Proxy port. Both clients connect to this address.")
        .defaultValue(25566)
        .min(1)
        .max(65535)
        .sliderRange(1024, 65535)
        .build()
    );

    private final Setting<Keybind> handoverKey = sgGeneral.add(new KeybindSetting.Builder()
        .name("handover-key")
        .description("Hand control over to the other client, or take it back.")
        .defaultValue(Keybind.none())
        .build()
    );

    private final Setting<Boolean> notifications = sgGeneral.add(new BoolSetting.Builder()
        .name("notifications")
        .description("Announce connections, control handovers and the end of a session in chat.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> detached = sgGeneral.add(new BoolSetting.Builder()
        .name("detached")
        .description("Run the proxy in its own process, so closing the game leaves the pair connected.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Integer> idleMinutes = sgGeneral.add(new IntSetting.Builder()
        .name("detached-idle-minutes")
        .description("A detached proxy with no clients for this long stops itself. 0 keeps it forever.")
        .defaultValue(30)
        .min(0)
        .sliderRange(0, 120)
        .build()
    );

    private ProxyServer server;
    /**
     * Set and cleared on the render thread, except for one case: {@link #onProxyLost()} clears
     * it from the control channel's reader thread when the child dies unexpectedly. Volatile
     * so that write is visible the next time the render thread checks, rather than possibly
     * never.
     */
    private volatile DetachedProxy detachedProxy;

    public DualClient() {
        super(SmoleAddon.CATEGORY, "dual-client",
            "Two clients on one account on one server: a built-in proxy.");

        // Meteor's Modules.onGameLeft calls onDeactivate on every active module that does not
        // claim the main menu, and onGameJoined activates it again. For this module that is
        // backwards: the pair joins the proxy *from* the menu, so a listener that closes on
        // the way out is a listener no client can ever reach. Claiming the menu also keeps
        // the module from being re-activated on the join it is itself carrying, which would
        // try to bind the port a second time.
        runInMainMenu = true;
    }

    @Override
    public void onActivate() {
        // The module is enabled while playing on the server the pair is meant to join, so that
        // server is the address — typing it into the setting as well is one more place to get
        // it wrong, and a wrong one is only found out after two clients have already paired.
        ServerData current = mc.getCurrentServer();
        String upstream = UpstreamAddress.pick(current == null ? null : current.ip,
            serverAddress.get(), bindAddress.get(), bindPort.get());
        if (!upstream.equals(serverAddress.get())) {
            serverAddress.set(upstream);
            info("server-address taken from the server you are on: %s", upstream);
        }

        if (upstream.isBlank()) {
            error("Set server-address first.");
            toggle();
            return;
        }

        if (detached.get()) {
            Path directory = FabricLoader.getInstance().getGameDir().resolve("dualclient");
            try {
                DetachedProxy adopted = DetachedProxy.adopt(directory, sessionListener(), this::onProxyLost);
                detachedProxy = adopted;
                // The child was launched with whatever bind setting was in force then, which is
                // not necessarily the one above: naming its own address is what tells the user
                // where the pair actually has to connect.
                info("Attached to the detached proxy listening on %s:%s → %s",
                    adopted.bindAddress(), adopted.bindPort(), adopted.serverAddress());
            } catch (IOException adoptFailed) {
                try {
                    detachedProxy = DetachedProxy.launch(
                        new ProxyServer.Settings(bindAddress.get(), bindPort.get(), upstream),
                        idleMinutes.get(), directory, sessionListener(), this::onProxyLost);
                    info("Detached proxy listening on %s:%s → %s", bindAddress.get(), bindPort.get(), upstream);
                } catch (IOException e) {
                    error("Could not start the detached proxy: %s", String.valueOf(e.getMessage()));
                    toggle();
                }
            }
            return;
        }

        try {
            server = new ProxyServer(
                new ProxyServer.Settings(bindAddress.get(), bindPort.get(), upstream), sessionListener());
            server.start();
            info("Proxy listening on %s:%s → %s", bindAddress.get(), bindPort.get(), upstream);
        } catch (Exception e) {
            SmoleAddon.LOG.warn("DualClient: failed to start the proxy", e);
            error("Failed to start the proxy: %s", String.valueOf(e.getMessage()));
            server = null;
            toggle();
        }
    }

    /** What the child dying under us looks like — the control reader is not the render thread. */
    private void onProxyLost() {
        detachedProxy = null;
        mc.execute(() -> error("DualClient: the detached proxy is gone."));
    }

    @Override
    public void onDeactivate() {
        // Captured once: onProxyLost() can null the field out from the control channel's
        // reader thread between the check below and the call, and a stale-but-stable
        // reference is safe to call quit() on, while a re-read after the check is not.
        DetachedProxy detached = detachedProxy;
        if (detached != null) {
            detached.quit();
            detachedProxy = null;
            return;
        }
        if (server == null) return;
        server.close();
        server = null;
    }

    /**
     * {@code .dualclient stop}: ends the session and leaves the listener bound. The module
     * stays enabled, so the next pair connects without a toggle; only disabling the module
     * closes the listener.
     *
     * @return false when there was no session to stop
     */
    public boolean stopSession() {
        DetachedProxy detached = detachedProxy;
        if (detached == null) return server != null && server.requestStop();
        try {
            return detached.stop();
        } catch (IOException e) {
            error("Could not reach the detached proxy: %s", String.valueOf(e.getMessage()));
            return false;
        }
    }

    public void swap() {
        DetachedProxy detached = detachedProxy;
        if (detached != null) {
            // A keybind fires this on the render thread, once per press, and a round trip to
            // the child is bounded in seconds rather than frames. Enabling and disabling can
            // afford to wait for the channel; a handover cannot.
            Thread.ofVirtual().name("dualclient-swap").start(() -> {
                try {
                    detached.swap();
                } catch (IOException e) {
                    mc.execute(() -> error("Could not reach the detached proxy: %s",
                        String.valueOf(e.getMessage())));
                }
            });
            return;
        }
        if (server == null) {
            error("The proxy is not running.");
            return;
        }
        server.requestSwap();
    }

    public ProxyState state() {
        DetachedProxy detached = detachedProxy;
        if (detached != null) return detached.state();
        return server == null ? ProxyState.OFF : server.state();
    }

    @EventHandler
    private void onKey(KeyInputEvent event) {
        if (event.action == KeyAction.Press && handoverKey.get().matches(event.input)) swap();
    }

    @EventHandler
    private void onMouseClick(MouseClickEvent event) {
        if (event.action == KeyAction.Press && handoverKey.get().matches(event.input)) swap();
    }

    private SessionListener sessionListener() {
        return new SessionListener() {
            @Override
            public void onClientJoined(ClientId client) {
                say("DualClient: %s client connected.", name(client));
            }

            @Override
            public void onClientLeft(ClientId client) {
                say("DualClient: %s client disconnected.", name(client));
            }

            @Override
            public void onControlChanged(ClientId active) {
                say("DualClient: %s client has control.", name(active));
            }

            @Override
            public void onSessionEnded(String reason) {
                say("DualClient: session ended — %s.", reason);
            }
        };
    }

    private static String name(ClientId client) {
        return client == ClientId.PRIMARY ? "primary" : "secondary";
    }

    /** Chat is the render thread's; the proxy's threads are not. */
    private void say(String message, Object... args) {
        if (!notifications.get()) return;
        mc.execute(() -> info(message, args));
    }
}
