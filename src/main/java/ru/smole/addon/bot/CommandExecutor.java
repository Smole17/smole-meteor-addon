package ru.smole.addon.bot;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.text.Text;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.feature.SuperMiner;

/**
 * The only class in this package that knows Minecraft exists.
 *
 * <p><b>Client thread only.</b> Every method here reads or writes client state; the
 * caller is responsible for the {@code mc.execute} hop and for sending the reply back
 * off-thread afterwards.
 *
 * <p>Timers are not kept here. Anything that has to happen later — resuming after a
 * pause, reconnecting a moment after a disconnect — goes to {@link Host}, whose owner
 * has a scheduler that keeps running while the client sits at the main menu with no
 * world to tick.
 */
public final class CommandExecutor {

    /**
     * What became of an attempt to publish something to the operator's channel.
     *
     * <p>A boolean was not enough: a post can fail because there is no world to look at,
     * or because no {@code channel-id} has been configured — the likeliest first-run
     * misconfiguration of the two — and reporting the second as the first sends the
     * operator looking in entirely the wrong place.
     */
    public enum PostResult {
        /** It went to the channel. */
        POSTED,
        /** No world, or no player in it. */
        NOT_IN_GAME,
        /** No {@code channel-id} is set, so there is nowhere for it to go. */
        NO_CHANNEL
    }

    /** What the executor needs from the module that owns it. */
    public interface Host {
        /** Publish the full status embed with a screenshot. */
        PostResult postStatus();
        /** Publish a bare screenshot. */
        PostResult postSnapshot(boolean inventory);
        /** Re-enable SuperMiner after N minutes, replacing any pending resume. */
        void schedulePause(int minutes);
        /** Drop a pending resume. */
        void cancelPause();
        /** The server we were last connected to, remembered across a disconnect. */
        ServerInfo lastServer();
        /** Connect to this server shortly, off the current tick. */
        void scheduleReconnect(ServerInfo server);
    }

    private static final int MIN_PAUSE_MINUTES = 1;
    private static final int MAX_PAUSE_MINUTES = 240;
    /** Leaves room for the "and N more" tail under Discord's 2000-character body limit. */
    private static final int LIST_BUDGET = 1800;

    private final MinecraftClient mc;
    private final Host host;

    public CommandExecutor(MinecraftClient mc, Host host) {
        this.mc = mc;
        this.host = host;
    }

    public CommandReply execute(BotCommand cmd) {
        try {
            return switch (cmd.name()) {
                case CommandCatalog.STATUS -> status();
                case CommandCatalog.MINER -> miner(cmd.option("state", "toggle"));
                case CommandCatalog.PAUSE -> pause(cmd.optionInt("minutes", 5));
                case CommandCatalog.SAY -> say(cmd.option("text", ""));
                case CommandCatalog.DISCONNECT -> disconnect(cmd.option("reason", ""));
                case CommandCatalog.RECONNECT -> reconnect();
                case CommandCatalog.SHOT -> shot(cmd.optionBool("inventory", false));
                case CommandCatalog.MODULES -> modules(cmd.option("filter", ""));
                case CommandCatalog.TOGGLE -> toggle(cmd.option("module", ""));
                default -> CommandReply.text("I do not know the command /" + cmd.name() + ".");
            };
        } catch (Throwable t) {
            // The reply is the only channel back to someone who is not at the keyboard;
            // an exception that reaches the caller leaves them staring at "thinking".
            SmoleAddon.LOG.debug("Bot command /{} failed", cmd.name(), t);
            return CommandReply.text("/" + cmd.name() + " failed: " + t);
        }
    }

    private CommandReply status() {
        SuperMiner miner = Modules.get().get(SuperMiner.class);
        String state = miner != null && miner.isActive() ? "running" : "stopped";
        PostResult posted = host.postStatus();
        if (posted != PostResult.POSTED) {
            return CommandReply.text("SuperMiner is " + state + ", but " + whyNot(posted) + ".");
        }
        return CommandReply.text("SuperMiner is " + state + ". Status posted to the channel.");
    }

    /** Reads as the tail of a sentence, and names the actual problem. */
    private static String whyNot(PostResult result) {
        return result == PostResult.NO_CHANNEL
            ? "channel-id is not set on the smole-bot module, so there is nowhere to post it"
            : "there is no world to look at";
    }

    private CommandReply miner(String state) {
        SuperMiner miner = Modules.get().get(SuperMiner.class);
        if (miner == null) return CommandReply.text("SuperMiner is not registered.");

        boolean wantActive = switch (state) {
            case "start" -> true;
            case "stop" -> false;
            default -> !miner.isActive();
        };

        // An explicit start or stop overrules a pause that is still counting down;
        // otherwise the timer would undo what was just asked for.
        host.cancelPause();

        if (wantActive == miner.isActive()) {
            return CommandReply.text("SuperMiner is already " + (wantActive ? "running" : "stopped") + ".");
        }
        miner.toggle();
        return CommandReply.text("SuperMiner " + (wantActive ? "started" : "stopped") + ".");
    }

    private CommandReply pause(int minutes) {
        SuperMiner miner = Modules.get().get(SuperMiner.class);
        if (miner == null) return CommandReply.text("SuperMiner is not registered.");

        int clamped = Math.max(MIN_PAUSE_MINUTES, Math.min(MAX_PAUSE_MINUTES, minutes));
        if (miner.isActive()) miner.toggle();
        host.schedulePause(clamped);
        return CommandReply.text("SuperMiner stopped. It will start again in " + clamped + " min.");
    }

    private CommandReply say(String text) {
        if (text.isBlank()) return CommandReply.text("Nothing to say.");
        if (mc.player == null || mc.getNetworkHandler() == null) {
            return CommandReply.text("Not in game.");
        }
        // Routes a leading slash to sendChatCommand and everything else to
        // sendChatMessage — the same split the client makes when you type it yourself.
        ChatUtils.sendPlayerMsg(text);
        return CommandReply.text("Sent: " + text);
    }

    private CommandReply disconnect(String reason) {
        if (mc.world == null || mc.getNetworkHandler() == null) {
            return CommandReply.text("Not in game.");
        }
        String shown = reason.isBlank() ? "Disconnected by bot" : reason;
        mc.getNetworkHandler().getConnection().disconnect(Text.literal(shown));
        return CommandReply.text("Left the server: " + shown);
    }

    private CommandReply reconnect() {
        ServerInfo target = mc.getCurrentServerEntry() != null
            ? mc.getCurrentServerEntry()
            : host.lastServer();
        if (target == null) return CommandReply.text("No server to reconnect to.");

        if (mc.getNetworkHandler() != null) {
            mc.getNetworkHandler().getConnection().disconnect(Text.literal("Reconnecting"));
        }
        // Not inline: connecting in the same tick as the disconnect races the client's
        // own teardown. The host waits a moment and hops back to the client thread.
        host.scheduleReconnect(target);
        return CommandReply.text("Reconnecting to " + target.address + "…");
    }

    private CommandReply shot(boolean inventory) {
        PostResult posted = host.postSnapshot(inventory);
        if (posted != PostResult.POSTED) {
            return CommandReply.text("Nothing was posted: " + whyNot(posted) + ".");
        }
        return CommandReply.text(inventory
            ? "Screenshot and inventory posted to the channel."
            : "Screenshot posted to the channel.");
    }

    private CommandReply modules(String filter) {
        String needle = filter == null ? "" : filter.trim().toLowerCase(Locale.ROOT);

        List<String> lines = new ArrayList<>();
        for (Module module : Modules.get().getAll()) {
            if (!needle.isEmpty() && !module.name.toLowerCase(Locale.ROOT).contains(needle)) continue;
            lines.add((module.isActive() ? "[on]  " : "[off] ") + module.name);
        }
        if (lines.isEmpty()) {
            return CommandReply.text(needle.isEmpty()
                ? "No modules are registered."
                : "No module name contains \"" + filter + "\".");
        }
        lines.sort(String::compareTo);
        return CommandReply.text("```\n" + capped(lines) + "\n```");
    }

    private CommandReply toggle(String name) {
        String wanted = name == null ? "" : name.trim();
        if (wanted.isEmpty()) return CommandReply.text("Which module?");

        Module module = Modules.get().get(wanted);
        if (module == null) {
            List<String> names = new ArrayList<>();
            for (Module candidate : Modules.get().getAll()) names.add(candidate.name);
            List<String> near = NearestName.closest(wanted, names, 3);
            return CommandReply.text(near.isEmpty()
                ? "There is no module called \"" + wanted + "\"."
                : "There is no module called \"" + wanted + "\". Did you mean "
                    + String.join(", ", near) + "?");
        }

        module.toggle();
        return CommandReply.text(module.name + " is now " + (module.isActive() ? "on" : "off") + ".");
    }

    private static String capped(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (String line : lines) {
            if (sb.length() + line.length() + 1 > LIST_BUDGET) break;
            if (sb.length() > 0) sb.append('\n');
            sb.append(line);
            shown++;
        }
        // Never truncate silently: a list that quietly stops looks complete.
        if (shown < lines.size()) {
            sb.append("\n… and ").append(lines.size() - shown).append(" more");
        }
        return sb.toString();
    }
}
