package ru.smole.addon.proxy;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import meteordevelopment.meteorclient.commands.Command;
import meteordevelopment.meteorclient.systems.modules.Modules;
import net.minecraft.client.multiplayer.ClientSuggestionProvider;

/** {@code .dualclient status|swap|stop}. */
public class DualClientCommand extends Command {

    public DualClientCommand() {
        super("dualclient", "Controls the DualClient proxy.", "dc");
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
            if (module == null) error("The dual-client module was not found.");
            else module.swap();
            return SINGLE_SUCCESS;
        }));

        builder.then(literal("stop").executes(context -> {
            DualClient module = module();
            if (module == null) error("The dual-client module was not found.");
            else if (module.stopSession()) info("Session stopped, the proxy keeps listening.");
            else info("No session is running.");
            return SINGLE_SUCCESS;
        }));
    }

    private void status() {
        DualClient module = module();
        if (module == null) {
            error("The dual-client module was not found.");
            return;
        }

        ProxyState state = module.state();
        if (!state.listening()) {
            info("The proxy is not running.");
            return;
        }

        info("Listening → %s", state.serverAddress());
        info("Primary: %s, secondary: %s",
            state.primaryOnline() ? "online" : "offline",
            state.secondaryOnline() ? "online" : "offline");
        if (state.sessionRunning()) {
            info("Control: %s, nickname: %s",
                state.active() == ClientId.PRIMARY ? "primary" : "secondary",
                state.nickname());
        }
    }

    private static DualClient module() {
        return Modules.get().get(DualClient.class);
    }
}
