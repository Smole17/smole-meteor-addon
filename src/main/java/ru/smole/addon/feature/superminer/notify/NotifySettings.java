package ru.smole.addon.feature.superminer.notify;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringListSetting;
import meteordevelopment.meteorclient.settings.StringSetting;

public final class NotifySettings {

    private static final int MAX_IMAGE_BYTES = 7_500_000;

    public enum Quality {
        Low(854, 0.70f),
        Medium(1280, 0.85f),
        High(1920, 0.90f);

        private final int width;
        private final float quality;

        Quality(int width, float quality) {
            this.width = width;
            this.quality = quality;
        }

        public AlertNotifier.ImageQuality toImageQuality() {
            return new AlertNotifier.ImageQuality(width, quality, MAX_IMAGE_BYTES);
        }
    }

    private final Setting<String> mention;
    private final Setting<Severity> mentionFrom;

    private final Setting<Boolean> notifyFailsafe;
    private final Setting<Boolean> notifyChat;
    private final Setting<Boolean> notifyDisconnect;
    private final Setting<Boolean> notifyDeath;
    private final Setting<Double> lowHealth;
    private final Setting<Boolean> notifyStuck;
    private final Setting<Integer> stuckMinutes;
    private final Setting<Boolean> notifySession;
    private final Setting<Boolean> notifyStatus;
    private final Setting<Integer> statusInterval;

    private final Setting<List<String>> chatKeywords;
    private final Setting<Integer> chatContextLines;

    private ChatKeywords compiledKeywords = ChatKeywords.NONE;

    private final Setting<Boolean> screenshotStatus;
    private final Setting<Boolean> screenshotAlerts;
    private final Setting<Boolean> screenshotInventory;

    public NotifySettings(SettingGroup sg) {
        mention = sg.add(new StringSetting.Builder()
            .name("notify-mention")
            .description("Pinged before the message, e.g. <@123456789>. Empty means every message arrives quietly.")
            .defaultValue("")
            .build());

        mentionFrom = sg.add(new EnumSetting.Builder<Severity>()
            .name("mention-from")
            .description("Ping only at this severity and above. A phone that buzzes every 15 minutes for a routine status trains you to ignore it, which costs you the one message that mattered.")
            .defaultValue(Severity.WARN)
            .visible(() -> !mention.get().isBlank())
            .build());

        notifyFailsafe = sg.add(new BoolSetting.Builder()
            .name("notify-failsafe")
            .description("Report failsafe trips: forced rotation, teleport, player nearby, world change.")
            .defaultValue(true)
            .build());

        notifyChat = sg.add(new BoolSetting.Builder()
            .name("notify-chat")
            .description("Report when your name or a keyword appears in chat. This is the one that catches a staff member talking to you.")
            .defaultValue(true)
            .build());

        notifyDisconnect = sg.add(new BoolSetting.Builder()
            .name("notify-disconnect")
            .description("Report a kick, a timeout or a lost connection, with the reason the server gave.")
            .defaultValue(true)
            .build());

        notifyDeath = sg.add(new BoolSetting.Builder()
            .name("notify-death")
            .description("Report death and, below the threshold, low health.")
            .defaultValue(true)
            .build());

        lowHealth = sg.add(new DoubleSetting.Builder()
            .name("low-health")
            .description("Health at or below this reports once; it re-arms after healing 2 HP above it. 0 reports death only.")
            .defaultValue(8.0)
            .min(0.0)
            .sliderRange(0.0, 20.0)
            .visible(notifyDeath::get)
            .build());

        notifyStuck = sg.add(new BoolSetting.Builder()
            .name("notify-stuck")
            .description("Report when the module is running but no block has broken for a while — the quiet failure that otherwise wastes a whole session.")
            .defaultValue(true)
            .build());

        stuckMinutes = sg.add(new IntSetting.Builder()
            .name("stuck-minutes")
            .description("Minutes without a single block break before reporting stuck. Reports once, then re-arms on the next real break.")
            .defaultValue(5)
            .min(1)
            .sliderRange(1, 60)
            .visible(notifyStuck::get)
            .build());

        notifySession = sg.add(new BoolSetting.Builder()
            .name("notify-session")
            .description("Report the module being toggled on and off. The start message doubles as a check that the bot is connected and can post to the channel, while you are still at the keyboard to fix it.")
            .defaultValue(true)
            .build());

        notifyStatus = sg.add(new BoolSetting.Builder()
            .name("notify-status")
            .description("Send a periodic status: uptime, blocks, BPS, health, coordinates.")
            .defaultValue(true)
            .build());

        statusInterval = sg.add(new IntSetting.Builder()
            .name("status-interval")
            .description("Minutes between status messages.")
            .defaultValue(15)
            .min(1)
            .sliderRange(1, 240)
            .visible(notifyStatus::get)
            .build());

        chatKeywords = sg.add(new StringListSetting.Builder()
            .name("chat-keywords")
            .description("Extra triggers, each a Java regular expression matched anywhere in a line, ignoring case. Characters like [ ] ( ) ? * . are syntax, not text. Your own name always counts and does not need listing.")
            .defaultValue(List.of())
            .visible(notifyChat::get)
            .build());

        chatContextLines = sg.add(new IntSetting.Builder()
            .name("chat-context-lines")
            .description("Recent chat lines attached to alerts, so 'stop' arrives with the three lines that led to it. 0 turns context off. Routine status messages never carry it.")
            .defaultValue(10)
            .min(0)
            .sliderRange(0, 25)
            .build());

        screenshotStatus = sg.add(new BoolSetting.Builder()
            .name("screenshot-status")
            .description("Attach a screenshot to the periodic status.")
            .defaultValue(true)
            .build());

        screenshotAlerts = sg.add(new BoolSetting.Builder()
            .name("screenshot-alerts")
            .description("Attach a screenshot to alerts. A picture of the moment a staff member messaged you says more than any text the addon can assemble.")
            .defaultValue(true)
            .build());

        screenshotInventory = sg.add(new BoolSetting.Builder()
            .name("screenshot-inventory")
            .description("Also attach a shot of the inventory GUI. Opens the inventory for one frame and closes it — the same packets a player pressing E produces — so mining pauses for a tick or two.")
            .defaultValue(false)
            .visible(() -> screenshotStatus.get() || screenshotAlerts.get())
            .build());
    }

    public AlertDispatcher.Config config(String url) {
        Set<NotifyKind> enabled = EnumSet.noneOf(NotifyKind.class);
        if (notifyFailsafe.get()) enabled.add(NotifyKind.FAILSAFE);
        if (notifyChat.get()) enabled.add(NotifyKind.CHAT_MENTION);
        if (notifyDisconnect.get()) enabled.add(NotifyKind.DISCONNECT);
        if (notifyDeath.get()) {
            enabled.add(NotifyKind.DEATH);
            enabled.add(NotifyKind.LOW_HEALTH);
        }
        if (notifyStuck.get()) enabled.add(NotifyKind.STUCK);
        if (notifySession.get()) {
            enabled.add(NotifyKind.SESSION_START);
            enabled.add(NotifyKind.SESSION_END);
        }
        if (notifyStatus.get()) enabled.add(NotifyKind.STATUS);

        return new AlertDispatcher.Config(
            url,
            mention.get(),
            mentionFrom.get(),
            enabled,
            screenshotStatus.get(),
            screenshotAlerts.get(),
            screenshotInventory.get(),
            chatContextLines.get());
    }

    public boolean statusEnabled() {
        return notifyStatus.get();
    }

    public int statusIntervalMinutes() {
        return statusInterval.get();
    }

    public double lowHealth() {
        return lowHealth.get();
    }

    public boolean stuckEnabled() {
        return notifyStuck.get();
    }

    public int stuckMinutes() {
        return stuckMinutes.get();
    }

    public boolean sessionEnabled() {
        return notifySession.get();
    }

    public boolean chatEnabled() {
        return notifyChat.get();
    }

    public ChatKeywords chatKeywords() {
        compiledKeywords = compiledKeywords.updatedFor(chatKeywords.get());
        return compiledKeywords;
    }

    public int chatContextLines() {
        return chatContextLines.get();
    }
}
