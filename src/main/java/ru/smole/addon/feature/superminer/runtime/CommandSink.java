package ru.smole.addon.feature.superminer.runtime;

import meteordevelopment.meteorclient.commands.Commands;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import net.minecraft.client.Minecraft;

public final class CommandSink {

    private CommandSink() { }

    public static void send(String line, String label) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.getConnection() == null) return;

        if (line.startsWith(".")) {
            try {
                Commands.dispatch(line.substring(1));
            } catch (Exception e) {
                ChatUtils.warning("SuperMiner: " + label + " failed: " + line);
            }
            return;
        }
        ChatUtils.sendPlayerMsg(line);
    }
}
