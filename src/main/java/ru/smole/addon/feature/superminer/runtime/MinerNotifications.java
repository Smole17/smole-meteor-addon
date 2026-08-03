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
import net.minecraft.client.MinecraftClient;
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

/**
 * Everything the miner tells the outside world.
 *
 * <p>The module publishes facts; every judgement about whether and how one is
 * delivered lives in the notify package. See {@code AlertDispatcher} for why the
 * rate limits are per-kind and not one shared window.
 *
 * <p>Nothing network-facing is owned here either. {@link SmoleBot} owns the
 * token, the socket and the screenshot source, because it is the module that
 * stays enabled — it has to outlive SuperMiner being toggled off, which is
 * exactly when the most important alerts are sent.
 */
public final class MinerNotifications {

    /** How many chat lines to keep. Larger than the maximum context setting so
     *  raising that setting mid-session still has history to draw on. */
    private static final int CHAT_RING = 64;
    /** Re-arm band for the low-health report, in HP. */
    private static final double LOW_HEALTH_HYSTERESIS = 2.0;

    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final MinerSettings cfg;

    /** The live break-gate census, shared by reference with the miner: the
     *  "Not mining" alert has to name the gate that stalled it, and that
     *  evidence only exists on the session where the bug happens. */
    private final int[] blockedSinceBreak;

    /** Whether the failsafe layer is deliberately holding control at that
     *  instant. A long pause easily outlasts the stuck threshold, and reporting
     *  that as stuck is a false alarm about the module obeying orders. */
    private final LongPredicate standingDown;

    private final ChatWatch chatWatch = new ChatWatch(CHAT_RING);
    private final SessionStats sessionStats = new SessionStats();
    private final HealthWatch healthWatch = new HealthWatch();

    /**
     * The desktop alert is deliberately not part of the notify pipeline below: {@link
     * #notify} returns early whenever no bot can deliver, and "nobody configured a bot"
     * is exactly the case this feature exists for. Construction touches no Minecraft
     * state and cannot fail, so unlike {@code notifier} it needs no lazy builder.
     */
    private final DesktopNotifier desktop = DesktopNotifier.createDefault();

    /** Session time spent, on the miner's own clock, for the status row. A function of
     *  {@code nowMs} rather than a plain supplier so it stays on the clock the caller is
     *  already holding. */
    private final LongUnaryOperator sessionElapsedMs;

    private AlertNotifier notifier;
    /** The source the notifier was built against, so a bot restart rebuilds it
     *  rather than keeping a capture machine nobody ticks any more. */
    private ScreenshotSource notifierSource;
    private long lastStatusMs;

    /** Why this session is about to end, when it is not simply being switched off.
     *  One-shot: consumed and cleared by {@link #endSession}. */
    private String endReason;

    public MinerNotifications(MinerSettings cfg, int[] blockedSinceBreak,
                              LongPredicate standingDown, LongUnaryOperator sessionElapsedMs) {
        this.cfg = cfg;
        this.blockedSinceBreak = blockedSinceBreak;
        this.standingDown = standingDown;
        this.sessionElapsedMs = sessionElapsedMs;
    }

    // ------------------------------------------------------------------ session

    public void startSession(long nowMs) {
        sessionStats.start(nowMs);
        healthWatch.reset();
        desktop.reset();
        chatWatch.clear();
        lastStatusMs = nowMs;
        // Reset only what already exists: notifier(bot) is the lazy builder, so calling
        // it unconditionally here would need a delivering bot just to construct an
        // AlertNotifier, including the overwhelmingly common case of nobody having
        // SmoleBot configured yet. A notifier built later, on first notify(), starts
        // with clean per-kind rate limits anyway, so there is nothing to lose by
        // skipping the reset when none exists yet.
        if (notifier != null) notifier.reset();
        if (cfg.notify.sessionEnabled()) {
            notify(NotifyEvent.of(NotifyKind.SESSION_START,
                "SuperMiner started", "Mining has begun.").withoutScreenshot());
        }
    }

    public void endSession(long nowMs) {
        String reason = endReason != null ? endReason : "The session has ended.";
        // Cleared even when nobody is listening, so a later ordinary stop cannot inherit
        // the reason of a session that ended hours ago.
        endReason = null;
        if (!cfg.notify.sessionEnabled()) return;
        notify(NotifyEvent.of(NotifyKind.SESSION_END, "SuperMiner stopped", reason)
            .withoutScreenshot()
            .withFields(sessionFields(nowMs)));
    }

    /** The hours budget ran out. Rides on the existing SESSION_END alert rather than a
     *  new NotifyKind: the embed already carries uptime, blocks, BPS and position, and a
     *  second kind would need its own rate-limit window to say one extra sentence. */
    public void noteSessionLimit(double hours) {
        endReason = String.format(Locale.ROOT, "Session limit reached (%.1f h).", hours);
    }

    public void recordPosition(double x, double y, double z) {
        sessionStats.recordPosition(x, y, z);
    }

    public void recordBreak(long nowMs) {
        sessionStats.recordBreak(nowMs);
    }

    // ------------------------------------------------------------------- events

    /**
     * A failsafe fired. A failsafe that ends the session outranks one that
     * pauses it: the first needs someone at the keyboard, the second recovers
     * alone.
     *
     * <p>{@code effective} is the reaction the failsafe layer actually applied, NOT
     * {@code cfg.failsafeReaction.get()}. Once {@code EscalationPolicy} has promoted
     * a configured Pause to a Disable, the setting still reads "Pause" — reporting
     * that would tell the operator, at CRITICAL severity, that the module merely
     * paused when it in fact switched itself off.
     */
    public void failsafeTripped(FailsafeType tripped, FailsafeReaction effective,
                                boolean disabling, long nowMs) {
        // Before notify(), and outside it: that path returns early without a delivering
        // bot, and this alert has to reach someone sitting at the machine regardless.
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

    /**
     * The chat trigger matched so often it must be matching routine server traffic,
     * so it disarmed itself. CRITICAL because the operator has to act: a silently
     * disabled detector is worse than one that was never enabled.
     */
    public void chatTriggerDisarmed(long nowMs) {
        notify(NotifyEvent.of(NotifyKind.FAILSAFE, "Chat failsafe disarmed",
                "Too many chat matches in a short window — it is matching routine "
                    + "server traffic, not staff. Narrow failsafe-chat-keywords, then "
                    + "re-toggle the module to re-arm it.")
            .withSeverity(Severity.CRITICAL)
            .withFields(sessionFields(nowMs)));
    }

    /** Client thread. Every line is remembered; only some are worth reporting. */
    public void onChatLine(String line) {
        chatWatch.record(line);

        if (!cfg.notify.chatEnabled() || deliveringBot() == null) return;
        if (mc.player == null) return;

        String self = mc.player.getGameProfile().name();
        if (ChatWatch.isAboutMe(line, self, cfg.notify.chatKeywords())) {
            notify(NotifyEvent.of(NotifyKind.CHAT_MENTION, "Mentioned in chat", line));
        }
    }

    /**
     * No screenshot: by the time this fires the world is gone, and the reason
     * string already carries what the operator needs — requesting a frame here
     * would only risk a capture that can never complete.
     */
    public void onDisconnected(String reason, long nowMs) {
        notify(NotifyEvent.of(NotifyKind.DISCONNECT, "Disconnected",
                reason == null || reason.isBlank() ? "No reason given." : reason)
            .withoutScreenshot()
            .withFields(sessionFields(nowMs)));
    }

    public void onGameLeft() {
        chatWatch.clear();
    }

    // -------------------------------------------------------------------- poll

    /** The notify sources that are polled rather than pushed. */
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

        // "Not mining" is only news when we were supposed to be mining. While the
        // failsafe layer holds control we are standing down on purpose — a long pause
        // easily outlasts the stuck threshold — and reporting that as stuck is a false
        // alarm about the module doing exactly what it was told. Same notion of
        // "holding" the tick loop uses to decide whether to stand down.
        boolean holding = standingDown.test(nowMs);

        if (cfg.notify.stuckEnabled() && !holding
            && sessionStats.stuckNow(nowMs, cfg.notify.stuckMinutes() * 60_000L)) {
            // Name the gate in the alert itself. "Not mining" alone has seven
            // possible causes that look identical from outside the game (see
            // BreakGatePolicy), and the one session where it reproduces is the only
            // chance to tell them apart — so the evidence has to travel with the
            // alert rather than wait in a chat line nobody is there to read.
            String census = BreakGatePolicy.census(blockedSinceBreak);
            List<NotifyEvent.Field> stuckFields = new ArrayList<>(sessionFields(nowMs));
            stuckFields.add(new NotifyEvent.Field("Break gate", census, false));
            notify(NotifyEvent.of(NotifyKind.STUCK, "Not mining",
                    "No block has broken in " + cfg.notify.stuckMinutes() + " min.")
                .withFields(stuckFields));
            // Also to latest.log, at INFO because a MC client does not print debug:
            // the log survives the session and can be sent verbatim.
            SmoleAddon.LOG.info("[SuperMiner] stuck {} min, break gate: {}",
                cfg.notify.stuckMinutes(), census);
        }

        if (cfg.notify.statusEnabled()
            && nowMs - lastStatusMs >= cfg.notify.statusIntervalMinutes() * 60_000L) {
            lastStatusMs = nowMs;
            notify(NotifyEvent.of(NotifyKind.STATUS, "SuperMiner status",
                    String.format(Locale.ROOT, "%.1f HP · %.0f food",
                        mc.player.getHealth(),
                        (float) mc.player.getHungerManager().getFoodLevel()))
                .withFields(sessionFields(nowMs)));
        }
    }

    // ------------------------------------------------------------------ fields

    /** The status rows, on the miner's own monotonic clock. Public because the bot
     *  builds the same embed for a {@code /status} typed by hand. */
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
        // Only when a limit is set: "1.4/0.0 h" would be noise on every other session.
        double limitHours = cfg.sessionLimitHours.get();
        if (limitHours > 0) {
            fields.add(new NotifyEvent.Field("Session",
                String.format(Locale.ROOT, "%.1f/%.1f h",
                    sessionElapsedMs.applyAsLong(nowMs) / 3_600_000.0, limitHours), true));
        }
        return List.copyOf(fields);
    }

    // --------------------------------------------------------------- delivery

    /** Publish a fact. Everything about whether and how it is delivered is decided
     *  inside the notify package. */
    private void notify(NotifyEvent event) {
        SmoleBot bot = deliveringBot();
        if (bot == null) return;
        notifier(bot).post(event, cfg.notify.config(bot.channelEndpoint()),
            bot.imageQuality(), MinerClock.nowMs());
    }

    /** The bot, if it is switched on and able to deliver. */
    private SmoleBot deliveringBot() {
        SmoleBot bot = Modules.get().get(SmoleBot.class);
        if (bot == null || !bot.isActive()) return null;
        if (bot.screenshots() == null || bot.transport() == null) return null;
        return bot;
    }

    /**
     * Built on first use and rebuilt whenever the bot hands over a new screenshot
     * source. Everything network-facing belongs to {@link SmoleBot}: it is the
     * module that stays enabled, so it is the only one that can own a socket and a
     * capture loop that must survive SuperMiner being toggled off.
     */
    private AlertNotifier notifier(SmoleBot bot) {
        ScreenshotSource source = bot.screenshots();
        if (notifier == null || notifierSource != source) {
            notifierSource = source;
            // Resolved here, with the source, rather than inside the send lambda: that
            // lambda runs on a worker thread, and the bot can be switched off between the
            // enqueue and the send, at which point bot.transport() is null and the message
            // dies as an uncaught NPE nobody sees.
            AlertNotifier.Transport transport = bot.transport();
            notifier = new AlertNotifier(
                new AlertDispatcher(),
                source,
                // Off the game thread: an HTTP round trip on the client thread would
                // stall the tick, and a stalled tick is its own tell.
                (url, contentType, body, nowMs) -> MeteorExecutor.execute(
                    () -> transport.post(url, contentType, body, nowMs)),
                new AlertNotifier.Context() {
                    @Override
                    public List<String> chatContext(int lines) {
                        return chatWatch.lastLines(lines);
                    }

                    @Override
                    public String footer() {
                        String server = mc.getCurrentServerEntry() != null
                            ? mc.getCurrentServerEntry().address : "singleplayer";
                        String who = mc.player != null ? mc.player.getGameProfile().name() : "?";
                        return server + " — " + who;
                    }

                    @Override
                    public String isoTimestamp(long nowMs) {
                        // Deliberately ignores nowMs. MinerClock.nowMs() is
                        // System.nanoTime()/1e6 — monotonic, with an origin that is
                        // arbitrary and NOT the epoch — so Instant.ofEpochMilli(nowMs)
                        // stamps every embed with a 1970 date. Everything else on that
                        // clock (rate-limit windows, the 429 backoff) only ever takes
                        // differences, which is exactly why they are correct and this
                        // is not. This is the one place that needs an absolute
                        // wall-clock; do not "consistency-fix" it back to nowMs.
                        // Sub-second drift to the actual send time does not matter.
                        return Instant.now().toString();
                    }
                },
                MeteorExecutor::execute,
                () -> "smole" + Long.toHexString(ThreadLocalRandom.current().nextLong()));
        }
        return notifier;
    }
}
