package ru.smole.addon.feature.superminer.runtime;

import meteordevelopment.meteorclient.commands.Commands;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import net.minecraft.client.MinecraftClient;

/**
 * The one place a configured command line becomes client traffic.
 *
 * <p>Two callers now type lines the operator wrote — the session limit when the hours
 * run out, and the failsafe when it commits — and the split between a Meteor command, a
 * server command and a chat message has to be identical for both. Kept as a static
 * helper rather than an injected object because there is nothing to configure: the
 * behaviour is the client's own, and a second implementation of it would be a bug.
 */
public final class CommandSink {

    private CommandSink() { }

    /**
     * Sends a configured line the way the client would if it were typed by hand.
     *
     * @param label what to call this list in the warning when a Meteor command throws
     */
    public static void send(String line, String label) {
        MinecraftClient mc = MinecraftClient.getInstance();
        // Both sinks below need a network handler; Commands.dispatch reads the command
        // source off it. Without one the caller's sequence still advances and the module
        // still stands down — there is simply nobody to say it to.
        if (mc.player == null || mc.getNetworkHandler() == null) return;

        if (line.startsWith(".")) {
            try {
                Commands.dispatch(line.substring(1));
            } catch (Exception e) {
                // Broader than the declared CommandSyntaxException on purpose: a Meteor
                // command can also throw while executing, and nothing a user types into
                // one of these lists may take down the tick.
                ChatUtils.warning("SuperMiner: " + label + " failed: " + line);
            }
            return;
        }
        // Routes a leading / to sendChatCommand and everything else to sendChatMessage —
        // the same split the client makes when you type it yourself.
        ChatUtils.sendPlayerMsg(line);
    }
}
