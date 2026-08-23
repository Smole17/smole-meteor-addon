package ru.smole.addon.proxy;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import meteordevelopment.meteorclient.commands.Command;
import meteordevelopment.meteorclient.systems.modules.Modules;
import net.minecraft.client.multiplayer.ClientSuggestionProvider;

/** {@code .dualclient status|swap|stop}. */
public class DualClientCommand extends Command {

    public DualClientCommand() {
        super("dualclient", "Управление прокси DualClient.", "dc");
    }

    @Override
    public void build(LiteralArgumentBuilder<ClientSuggestionProvider> builder) {
        builder.executes(context -> {
            status();
            return SINGLE_SUCCESS;
        });

        builder.then(literal("status").executes(context -> {
            status();
            return SINGLE_SUCCESS;
        }));

        builder.then(literal("swap").executes(context -> {
            DualClient module = module();
            if (module == null) error("Модуль dual-client не найден.");
            else module.swap();
            return SINGLE_SUCCESS;
        }));

        builder.then(literal("stop").executes(context -> {
            DualClient module = module();
            if (module == null) error("Модуль dual-client не найден.");
            else if (module.stopSession()) info("Сессия остановлена, прокси продолжает слушать.");
            else info("Сессия не запущена.");
            return SINGLE_SUCCESS;
        }));
    }

    private void status() {
        DualClient module = module();
        if (module == null) {
            error("Модуль dual-client не найден.");
            return;
        }

        ProxyState state = module.state();
        if (!state.listening()) {
            info("Прокси не запущен.");
            return;
        }

        info("Слушает → %s", state.serverAddress());
        info("Основной: %s, второй: %s",
            state.primaryOnline() ? "онлайн" : "нет",
            state.secondaryOnline() ? "онлайн" : "нет");
        if (state.sessionRunning()) {
            info("Управление: %s, ник: %s",
                state.active() == ClientId.PRIMARY ? "основной" : "второй",
                state.nickname());
        }
    }

    private static DualClient module() {
        return Modules.get().get(DualClient.class);
    }
}
