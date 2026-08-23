package ru.smole.addon.proxy;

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
import ru.smole.addon.SmoleAddon;

/**
 * Two clients on one account, without a second application: the module owns a listener the
 * clients connect to, and one upstream connection they share.
 *
 * <p>The listener's life is the module's, not the world's. Enable it, set the address, leave
 * the server you are on, and join the bind address — this client becomes the primary, and
 * the second client joins after it.
 */
public class DualClient extends Module {

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<String> serverAddress = sgGeneral.add(new StringSetting.Builder()
        .name("server-address")
        .description("Адрес настоящего сервера: host или host:port. SRV-записи разрешаются.")
        .defaultValue("")
        .build()
    );

    private final Setting<String> bindAddress = sgGeneral.add(new StringSetting.Builder()
        .name("bind-address")
        .description("Интерфейс, который слушает прокси. 0.0.0.0 — доступен и второму устройству в сети.")
        .defaultValue("0.0.0.0")
        .build()
    );

    private final Setting<Integer> bindPort = sgGeneral.add(new IntSetting.Builder()
        .name("bind-port")
        .description("Порт прокси. Оба клиента заходят на этот адрес.")
        .defaultValue(25566)
        .min(1)
        .max(65535)
        .sliderRange(1024, 65535)
        .build()
    );

    private final Setting<Keybind> handoverKey = sgGeneral.add(new KeybindSetting.Builder()
        .name("handover-key")
        .description("Передать управление другому клиенту или забрать его обратно.")
        .defaultValue(Keybind.none())
        .build()
    );

    private final Setting<Boolean> notifications = sgGeneral.add(new BoolSetting.Builder()
        .name("notifications")
        .description("Сообщать в чат о подключениях, передаче управления и завершении сессии.")
        .defaultValue(true)
        .build()
    );

    private ProxyServer server;

    public DualClient() {
        super(SmoleAddon.CATEGORY, "dual-client",
            "Два клиента под одним аккаунтом на одном сервере: встроенный прокси.");
    }

    @Override
    public void onActivate() {
        if (serverAddress.get().isBlank()) {
            error("Сначала укажи server-address.");
            toggle();
            return;
        }

        try {
            server = new ProxyServer(
                new ProxyServer.Settings(bindAddress.get(), bindPort.get(), serverAddress.get()), sessionListener());
            server.start();
            info("Прокси слушает %s:%s → %s", bindAddress.get(), bindPort.get(), serverAddress.get());
        } catch (Exception e) {
            SmoleAddon.LOG.warn("DualClient: failed to start the proxy", e);
            error("Не удалось запустить прокси: %s", String.valueOf(e.getMessage()));
            server = null;
            toggle();
        }
    }

    @Override
    public void onDeactivate() {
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
        return server != null && server.requestStop();
    }

    public void swap() {
        if (server == null) {
            error("Прокси не запущен.");
            return;
        }
        server.requestSwap();
    }

    public ProxyState state() {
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
                say("DualClient: %s клиент подключился.", name(client));
            }

            @Override
            public void onClientLeft(ClientId client) {
                say("DualClient: %s клиент отключился.", name(client));
            }

            @Override
            public void onControlChanged(ClientId active) {
                say("DualClient: управление у %s клиента.", name(active));
            }

            @Override
            public void onSessionEnded(String reason) {
                say("DualClient: сессия завершена — %s.", reason);
            }
        };
    }

    private static String name(ClientId client) {
        return client == ClientId.PRIMARY ? "основной" : "второй";
    }

    /** Chat is the render thread's; the proxy's threads are not. */
    private void say(String message, Object... args) {
        if (!notifications.get()) return;
        mc.execute(() -> info(message, args));
    }
}
