package ru.smole.addon.feature;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import meteordevelopment.meteorclient.events.game.GameLeftEvent;
import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.network.chat.Component;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.setting.ChatCommandListSetting;
import ru.smole.addon.util.TextUtil;

public class AutoChatCommand extends Module {

    private static final int MAX_MESSAGE_LENGTH = 256;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    // Declared before the setting: the setting's onChanged callback reaches for both.
    private final ChatCommandScheduler scheduler = new ChatCommandScheduler();
    private final Map<String, Pattern> patterns = new HashMap<>();

    public final Setting<List<ChatCommandRow>> rows = sgGeneral.add(new ChatCommandListSetting.Builder()
            .name("entries")
            .description("Regex -> command. Every rule whose regex is found in a received message sends its command after the delay, then stays quiet for the cooldown (both in ticks). $1..$9 in the command are replaced by the regex's capture groups, $$ is a literal dollar. The checkbox hides the matched message from chat.")
            .onChanged(v -> {
                patterns.clear();
                scheduler.retain(v);
            })
            .build()
    );

    public AutoChatCommand() {
        super(SmoleAddon.CATEGORY, "auto-chat-command", "Send a configured command when a received chat message matches a configured regex.");
    }

    @Override
    public void onActivate() {
        scheduler.clear();
        patterns.clear();
    }

    @Override
    public void onDeactivate() {
        scheduler.clear();
    }

    @EventHandler
    private void onChat(ReceiveMessageEvent event) {
        try {
            List<ChatCommandRow> rules = rows.get();
            if (rules.isEmpty()) return;

            Component message = event.getMessage();
            if (message == null) return;

            String line = TextUtil.uncolored(message.getString());
            if (line == null || line.isEmpty()) return;

            boolean hide = false;

            for (ChatCommandRow rule : rules) {
                Pattern pattern = pattern(rule.regex());
                if (pattern == null) continue;

                Matcher matcher = pattern.matcher(line);
                if (!matcher.find()) continue;

                // The flag is about the chat line, so it applies even when the rule itself
                // is busy and the match schedules nothing.
                hide |= rule.hide();

                String command = ChatCommandMatcher.expand(rule.command(), matcher);
                if (command.isBlank()) continue;

                scheduler.offer(rule, command);
            }

            if (hide) event.cancel();
        } catch (Throwable ignored) {
            // Never let a throw escape a chat listener: Meteor reports listener exceptions
            // via ChatUtils.error, which posts to chat and re-enters ReceiveMessageEvent,
            // producing unbounded recursion and StackOverflowError.
        }
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        // No player means no send path, so the timers freeze rather than dropping commands.
        if (mc.player == null) return;

        for (String command : scheduler.tick()) {
            ChatUtils.sendPlayerMsg(command.length() > MAX_MESSAGE_LENGTH ? command.substring(0, MAX_MESSAGE_LENGTH) : command);
        }
    }

    @EventHandler
    private void onGameLeft(GameLeftEvent event) {
        // A command matched on one server has no business firing on the next one.
        scheduler.clear();
    }

    /** Compiled patterns are cached by their text; a regex that does not compile caches as null. */
    private Pattern pattern(String regex) {
        if (regex == null || regex.isEmpty()) return null;
        if (patterns.containsKey(regex)) return patterns.get(regex);

        Pattern pattern = ChatCommandMatcher.compile(regex);
        patterns.put(regex, pattern);
        return pattern;
    }
}
