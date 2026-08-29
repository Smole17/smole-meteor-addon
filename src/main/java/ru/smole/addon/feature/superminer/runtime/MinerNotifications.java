package ru.smole.addon.feature.superminer.runtime;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongPredicate;
import java.util.function.LongUnaryOperator;

import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.network.MeteorExecutor;
import net.minecraft.client.Minecraft;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.desktop.DesktopNotifier;
import ru.smole.addon.feature.SmoleBot;
import ru.smole.addon.feature.superminer.BreakGatePolicy;
import ru.smole.addon.feature.superminer.failsafe.FailsafeReaction;
import ru.smole.addon.feature.superminer.failsafe.FailsafeType;
import ru.smole.addon.feature.superminer.notify.AlertDispatcher;
import ru.smole.addon.feature.superminer.notify.AlertNotifier;
import ru.smole.addon.feature.superminer.notify.ChatWatch;
import ru.smole.addon.feature.superminer.notify.HealthWatch;
import ru.smole.addon.feature.superminer.notify.NotifyEvent;
import ru.smole.addon.feature.superminer.notify.NotifyKind;
import ru.smole.addon.feature.superminer.notify.ScreenshotSource;
import ru.smole.addon.feature.superminer.notify.SessionStats;
import ru.smole.addon.feature.superminer.notify.Severity;

public final class MinerNotifications {

    private static final int CHAT_RING = 64;
    private static final double LOW_HEALTH_HYSTERESIS = 2.0;

    private final Minecraft mc = Minecraft.getInstance();
    private final MinerSettings cfg;

    private final int[] blockedSinceBreak;

    private final LongPredicate standingDown;

    private final ChatWatch chatWatch = new ChatWatch(CHAT_RING);
    private final SessionStats sessionStats = new SessionStats();
    private final HealthWatch healthWatch = new HealthWatch();

    private final DesktopNotifier desktop = DesktopNotifier.createDefault();

    private final LongUnaryOperator sessionElapsedMs;

    private AlertNotifier notifier;
    private ScreenshotSource notifierSource;
    private long lastStatusMs;

    private String endReason;

    public MinerNotifications(MinerSettings cfg, int[] blockedSinceBreak,
                              LongPredicate standingDown, LongUnaryOperator sessionElapsedMs) {
        this.cfg = cfg;
        this.blockedSinceBreak = blockedSinceBreak;
        this.standingDown = standingDown;
        this.sessionElapsedMs = sessionElapsedMs;
    }

    public void startSession(long nowMs) {
        sessionStats.start(nowMs);
        healthWatch.reset();
        desktop.reset();
        chatWatch.clear();
        lastStatusMs = nowMs;
        if (notifier != null) notifier.reset();
        if (cfg.notify.sessionEnabled()) {
            notify(NotifyEvent.of(NotifyKind.SESSION_START,
                "SuperMiner started", "Mining has begun.").withoutScreenshot());
        }
    }

    public void endSession(long nowMs) {
        String reason = endReason != null ? endReason : "The session has ended.";
        endReason = null;
        if (!cfg.notify.sessionEnabled()) return;
        notify(NotifyEvent.of(NotifyKind.SESSION_END, "SuperMiner stopped", reason)
            .withoutScreenshot()
            .withFields(sessionFields(nowMs)));
    }

    public void noteSessionLimit(double hours) {
        endReason = String.format(Locale.ROOT, "Session limit reached (%.1f h).", hours);
    }

    public void recordPosition(double x, double y, double z) {
        sessionStats.recordPosition(x, y, z);
    }

    public void recordBreak(long nowMs) {
        sessionStats.recordBreak(nowMs);
    }

    public void failsafeTripped(FailsafeType tripped, FailsafeReaction effective,
                                boolean disabling, long nowMs) {
        if (cfg.failsafeDesktopAlert.get()) {
            desktop.fire("SuperMiner failsafe",
                tripped.label() + " — " + effective, nowMs);
        }

        notify(NotifyEvent.of(NotifyKind.FAILSAFE,
                "Failsafe: " + tripped.label(),
                "Reaction: " + effective)
            .withSeverity(disabling ? Severity.CRITICAL : Severity.WARN)
            .withFields(sessionFields(nowMs)));
    }

    public void chatTriggerDisarmed(long nowMs) {
        notify(NotifyEvent.of(NotifyKind.FAILSAFE, "Chat failsafe disarmed",
                "Too many chat matches in a short window — it is matching routine "
                    + "server traffic, not staff. Narrow failsafe-chat-keywords, then "
                    + "re-toggle the module to re-arm it.")
            .withSeverity(Severity.CRITICAL)
            .withFields(sessionFields(nowMs)));
    }

    public void onChatLine(String line) {
        chatWatch.record(line);

        if (!cfg.notify.chatEnabled() || deliveringBot() == null) return;
        if (mc.player == null) return;

        String self = mc.player.getGameProfile().name();
        if (ChatWatch.isAboutMe(line, self, cfg.notify.chatKeywords())) {
            notify(NotifyEvent.of(NotifyKind.CHAT_MENTION, "Mentioned in chat", line));
        }
    }

    public void onDisconnected(String reason, long nowMs) {
        notify(NotifyEvent.of(NotifyKind.DISCONNECT, "Disconnected",
                reason == null || reason.isBlank() ? "No reason given." : reason)
            .withoutScreenshot()
            .withFields(sessionFields(nowMs)));
    }

    public void onGameLeft() {
        chatWatch.clear();
    }

    public void poll(long nowMs) {
        if (deliveringBot() == null) return;

        switch (healthWatch.poll(mc.player.getHealth(),
                cfg.notify.lowHealth(), LOW_HEALTH_HYSTERESIS)) {
            case DEATH -> notify(NotifyEvent.of(NotifyKind.DEATH, "You died",
                String.format(Locale.ROOT, "at %.0f %.0f %.0f",
                    sessionStats.lastX(), sessionStats.lastY(), sessionStats.lastZ())));
            case LOW_HEALTH -> notify(NotifyEvent.of(NotifyKind.LOW_HEALTH, "Low health",
                String.format(Locale.ROOT, "%.1f HP left", mc.player.getHealth())));
            case NONE -> { }
        }

        boolean holding = standingDown.test(nowMs);

        if (cfg.notify.stuckEnabled() && !holding
            && sessionStats.stuckNow(nowMs, cfg.notify.stuckMinutes() * 60_000L)) {
            String census = BreakGatePolicy.census(blockedSinceBreak);
            List<NotifyEvent.Field> stuckFields = new ArrayList<>(sessionFields(nowMs));
            stuckFields.add(new NotifyEvent.Field("Break gate", census, false));
            notify(NotifyEvent.of(NotifyKind.STUCK, "Not mining",
                    "No block has broken in " + cfg.notify.stuckMinutes() + " min.")
                .withFields(stuckFields));
            SmoleAddon.LOG.info("[SuperMiner] stuck {} min, break gate: {}",
                cfg.notify.stuckMinutes(), census);
        }

        if (cfg.notify.statusEnabled()
            && nowMs - lastStatusMs >= cfg.notify.statusIntervalMinutes() * 60_000L) {
            lastStatusMs = nowMs;
            notify(NotifyEvent.of(NotifyKind.STATUS, "SuperMiner status",
                    String.format(Locale.ROOT, "%.1f HP · %.0f food",
                        mc.player.getHealth(),
                        (float) mc.player.getFoodData().getFoodLevel()))
                .withFields(sessionFields(nowMs)));
        }
    }

    public List<NotifyEvent.Field> sessionFields(long nowMs) {
        long uptime = sessionStats.uptimeMs(nowMs);
        List<NotifyEvent.Field> fields = new ArrayList<>(5);
        fields.add(new NotifyEvent.Field("Uptime",
            String.format(Locale.ROOT, "%d min", uptime / 60_000L), true));
        fields.add(new NotifyEvent.Field("Blocks",
            Integer.toString(sessionStats.blocksBroken()), true));
        fields.add(new NotifyEvent.Field("BPS",
            String.format(Locale.ROOT, "%.1f", sessionStats.bps(nowMs)), true));
        fields.add(new NotifyEvent.Field("Position",
            String.format(Locale.ROOT, "%.0f %.0f %.0f",
                sessionStats.lastX(), sessionStats.lastY(), sessionStats.lastZ()), true));
        double limitHours = cfg.sessionLimitHours.get();
        if (limitHours > 0) {
            fields.add(new NotifyEvent.Field("Session",
                String.format(Locale.ROOT, "%.1f/%.1f h",
                    sessionElapsedMs.applyAsLong(nowMs) / 3_600_000.0, limitHours), true));
        }
        return List.copyOf(fields);
    }

    private void notify(NotifyEvent event) {
        SmoleBot bot = deliveringBot();
        if (bot == null) return;
        notifier(bot).post(event, cfg.notify.config(bot.channelEndpoint()),
            bot.imageQuality(), MinerClock.nowMs());
    }

    private SmoleBot deliveringBot() {
        SmoleBot bot = Modules.get().get(SmoleBot.class);
        if (bot == null || !bot.isActive()) return null;
        if (bot.screenshots() == null || bot.transport() == null) return null;
        return bot;
    }

    private AlertNotifier notifier(SmoleBot bot) {
        ScreenshotSource source = bot.screenshots();
        if (notifier == null || notifierSource != source) {
            notifierSource = source;
            AlertNotifier.Transport transport = bot.transport();
            notifier = new AlertNotifier(
                new AlertDispatcher(),
                source,
                (url, contentType, body, nowMs) -> MeteorExecutor.execute(
                    () -> transport.post(url, contentType, body, nowMs)),
                new AlertNotifier.Context() {
                    @Override
                    public List<String> chatContext(int lines) {
                        return chatWatch.lastLines(lines);
                    }

                    @Override
                    public String footer() {
                        String server = mc.getCurrentServer() != null
                            ? mc.getCurrentServer().ip : "singleplayer";
                        String who = mc.player != null ? mc.player.getGameProfile().name() : "?";
                        return server + " — " + who;
                    }

                    @Override
                    public String isoTimestamp(long nowMs) {
                        return Instant.now().toString();
                    }
                },
                MeteorExecutor::execute,
                () -> "smole" + Long.toHexString(ThreadLocalRandom.current().nextLong()));
        }
        return notifier;
    }
}
