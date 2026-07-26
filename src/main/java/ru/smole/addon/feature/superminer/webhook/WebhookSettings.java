package ru.smole.addon.feature.superminer.webhook;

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

/**
 * Every webhook setting, in its own class.
 *
 * <p>It lives here rather than in {@code SuperMiner} for a plain reason: that file is
 * already past five thousand lines, and twenty more settings inlined into it would
 * make the module harder to read for everyone who never touches the webhook. The
 * module ends up with one field and one accessor instead of three hundred lines.
 */
public final class WebhookSettings {

    /** Discord's attachment cap is 8 MB on an unboosted server; stop well short of it
     *  so the JSON part and the multipart framing cannot push a borderline frame over. */
    private static final int MAX_IMAGE_BYTES = 7_500_000;

    /** Downscale width and JPEG quality. Medium is the default so a frame lands in the
     *  low hundreds of kilobytes — readable on a phone, quick on a connection that is
     *  already carrying a game. */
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

        public WebhookNotifier.ImageQuality toImageQuality() {
            return new WebhookNotifier.ImageQuality(width, quality, MAX_IMAGE_BYTES);
        }
    }

    // --- transport ---

    private final Setting<String> url;
    private final Setting<String> mention;
    private final Setting<Severity> mentionFrom;

    // --- what to send ---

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

    // --- chat ---

    private final Setting<List<String>> chatKeywords;
    private final Setting<Integer> chatContextLines;

    /** Compiled from {@link #chatKeywords}, recompiled only when the operator edits it. */
    private ChatKeywords compiledKeywords = ChatKeywords.NONE;

    // --- screenshots ---

    private final Setting<Boolean> screenshotStatus;
    private final Setting<Boolean> screenshotAlerts;
    private final Setting<Boolean> screenshotInventory;
    private final Setting<Quality> quality;

    public WebhookSettings(SettingGroup sg) {
        url = sg.add(new StringSetting.Builder()
            .name("webhook-url")
            .description("Discord webhook URL. Empty turns the whole section off. NOTE: everything below is sent over the network to Discord — coordinates, chat lines and, when enabled, screenshots of your game and inventory.")
            .defaultValue("")
            .build());

        mention = sg.add(new StringSetting.Builder()
            .name("webhook-mention")
            .description("Pinged before the message, e.g. <@123456789>. Empty means every message arrives quietly.")
            .defaultValue("")
            .visible(() -> !url.get().isBlank())
            .build());

        mentionFrom = sg.add(new EnumSetting.Builder<Severity>()
            .name("mention-from")
            .description("Ping only at this severity and above. A phone that buzzes every 15 minutes for a routine status trains you to ignore it, which costs you the one message that mattered.")
            .defaultValue(Severity.WARN)
            .visible(() -> !url.get().isBlank() && !mention.get().isBlank())
            .build());

        notifyFailsafe = sg.add(new BoolSetting.Builder()
            .name("notify-failsafe")
            .description("Report failsafe trips: forced rotation, teleport, player nearby, world change.")
            .defaultValue(true)
            .visible(() -> !url.get().isBlank())
            .build());

        notifyChat = sg.add(new BoolSetting.Builder()
            .name("notify-chat")
            .description("Report when your name or a keyword appears in chat. This is the one that catches a staff member talking to you.")
            .defaultValue(true)
            .visible(() -> !url.get().isBlank())
            .build());

        notifyDisconnect = sg.add(new BoolSetting.Builder()
            .name("notify-disconnect")
            .description("Report a kick, a timeout or a lost connection, with the reason the server gave.")
            .defaultValue(true)
            .visible(() -> !url.get().isBlank())
            .build());

        notifyDeath = sg.add(new BoolSetting.Builder()
            .name("notify-death")
            .description("Report death and, below the threshold, low health.")
            .defaultValue(true)
            .visible(() -> !url.get().isBlank())
            .build());

        lowHealth = sg.add(new DoubleSetting.Builder()
            .name("low-health")
            .description("Health at or below this reports once; it re-arms after healing 2 HP above it. 0 reports death only.")
            .defaultValue(8.0)
            .min(0.0)
            .sliderRange(0.0, 20.0)
            .visible(() -> !url.get().isBlank() && notifyDeath.get())
            .build());

        notifyStuck = sg.add(new BoolSetting.Builder()
            .name("notify-stuck")
            .description("Report when the module is running but no block has broken for a while — the quiet failure that otherwise wastes a whole session.")
            .defaultValue(true)
            .visible(() -> !url.get().isBlank())
            .build());

        stuckMinutes = sg.add(new IntSetting.Builder()
            .name("stuck-minutes")
            .description("Minutes without a single block break before reporting stuck. Reports once, then re-arms on the next real break.")
            .defaultValue(5)
            .min(1)
            .sliderRange(1, 60)
            .visible(() -> !url.get().isBlank() && notifyStuck.get())
            .build());

        notifySession = sg.add(new BoolSetting.Builder()
            .name("notify-session")
            .description("Report the module being toggled on and off. The start message doubles as a check that the URL works, while you are still at the keyboard to fix it.")
            .defaultValue(true)
            .visible(() -> !url.get().isBlank())
            .build());

        notifyStatus = sg.add(new BoolSetting.Builder()
            .name("notify-status")
            .description("Send a periodic status: uptime, blocks, BPS, health, coordinates.")
            .defaultValue(true)
            .visible(() -> !url.get().isBlank())
            .build());

        statusInterval = sg.add(new IntSetting.Builder()
            .name("status-interval")
            .description("Minutes between status messages.")
            .defaultValue(15)
            .min(1)
            .sliderRange(1, 240)
            .visible(() -> !url.get().isBlank() && notifyStatus.get())
            .build());

        chatKeywords = sg.add(new StringListSetting.Builder()
            .name("chat-keywords")
            .description("Extra triggers, each a Java regular expression matched anywhere in a line, ignoring case. Characters like [ ] ( ) ? * . are syntax, not text. Your own name always counts and does not need listing.")
            .defaultValue(List.of())
            .visible(() -> !url.get().isBlank() && notifyChat.get())
            .build());

        chatContextLines = sg.add(new IntSetting.Builder()
            .name("chat-context-lines")
            .description("Recent chat lines attached to alerts, so 'stop' arrives with the three lines that led to it. 0 turns context off. Routine status messages never carry it.")
            .defaultValue(10)
            .min(0)
            .sliderRange(0, 25)
            .visible(() -> !url.get().isBlank())
            .build());

        screenshotStatus = sg.add(new BoolSetting.Builder()
            .name("screenshot-status")
            .description("Attach a screenshot to the periodic status.")
            .defaultValue(true)
            .visible(() -> !url.get().isBlank())
            .build());

        screenshotAlerts = sg.add(new BoolSetting.Builder()
            .name("screenshot-alerts")
            .description("Attach a screenshot to alerts. A picture of the moment a staff member messaged you says more than any text the addon can assemble.")
            .defaultValue(true)
            .visible(() -> !url.get().isBlank())
            .build());

        screenshotInventory = sg.add(new BoolSetting.Builder()
            .name("screenshot-inventory")
            .description("Also attach a shot of the inventory GUI. Opens the inventory for one frame and closes it — the same packets a player pressing E produces — so mining pauses for a tick or two.")
            .defaultValue(false)
            .visible(() -> !url.get().isBlank() && (screenshotStatus.get() || screenshotAlerts.get()))
            .build());

        quality = sg.add(new EnumSetting.Builder<Quality>()
            .name("screenshot-quality")
            .description("Low 854px, Medium 1280px, High 1920px. Medium keeps a frame in the low hundreds of kilobytes.")
            .defaultValue(Quality.Medium)
            .visible(() -> !url.get().isBlank() && (screenshotStatus.get() || screenshotAlerts.get()))
            .build());
    }

    /** Resolve the settings into the dispatcher's view of them. */
    public WebhookDispatcher.Config config() {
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

        return new WebhookDispatcher.Config(
            url.get(),
            mention.get(),
            mentionFrom.get(),
            enabled,
            screenshotStatus.get(),
            screenshotAlerts.get(),
            screenshotInventory.get(),
            chatContextLines.get());
    }

    public String url() {
        return url.get();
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

    /** Recompiles on read rather than through the setting's {@code onChanged} callback:
     *  that callback fires during config load and on every GUI edit, while recompiling
     *  on read does the work exactly once, on the thread that actually needs the
     *  result. */
    public ChatKeywords chatKeywords() {
        compiledKeywords = compiledKeywords.updatedFor(chatKeywords.get());
        return compiledKeywords;
    }

    public int chatContextLines() {
        return chatContextLines.get();
    }

    public WebhookNotifier.ImageQuality imageQuality() {
        return quality.get().toImageQuality();
    }
}
