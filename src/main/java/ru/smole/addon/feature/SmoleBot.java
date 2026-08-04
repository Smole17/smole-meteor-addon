package ru.smole.addon.feature;

import com.google.gson.JsonObject;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.network.MeteorExecutor;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.multiplayer.ConnectScreen;
import net.minecraft.client.network.ServerAddress;
import net.minecraft.client.network.ServerInfo;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.bot.*;
import ru.smole.addon.feature.superminer.notify.*;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A Discord bot that both reports and obeys.
 *
 * <p><b>Why this is its own module and not a SuperMiner setting group.</b> Two of the
 * commands only make sense while SuperMiner is off — starting it, and reconnecting
 * after a kick that stopped it. A bot whose lifetime were the miner's could never serve
 * either, which is to say it could not be recovered remotely at all.
 *
 * <p>It also owns the screenshot source, for the same reason: the source advances one
 * step per client tick, and SuperMiner only ticks while it is enabled. Hanging it here
 * is what makes {@code /shot} work when the miner is stopped.
 */
public class SmoleBot extends Module {

    /** How long after a disconnect to attempt the reconnect, in milliseconds. */
    private static final long RECONNECT_DELAY_MS = 3_000L;
    /** Deadline the screenshot state machine gets to produce a frame. */
    private static final long SHOT_DEADLINE_MS = 4_000L;
    /** At most one unauthorised-access alert per user per this many milliseconds. */
    private static final long UNAUTHORISED_ALERT_WINDOW_MS = 60_000L;
    /** Past this many tracked ids the throttle map is swept of expired entries, so a map
     *  keyed by ids anyone in the guild can supply cannot grow without bound. */
    private static final int UNAUTHORISED_ALERT_MAX_TRACKED = 256;
    /** At most one "Discord refused the channel post" line per this many milliseconds. */
    private static final long POST_FAILURE_WINDOW_MS = 60_000L;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<String> token = sgGeneral.add(new StringSetting.Builder()
        .name("bot-token")
        .description("Discord bot token. WARNING: stored in plain text in the Meteor config, and anyone who reads it can control this Minecraft account.")
        .defaultValue("")
        .build());

    private final Setting<String> channelId = sgGeneral.add(new StringSetting.Builder()
        .name("channel-id")
        .description("The channel status, screenshots and alerts are posted to. Paste the id, the channel link, or a #channel mention — all three work. Empty means nothing is reported, though commands still work.")
        .defaultValue("")
        .build());

    private final Setting<List<String>> allowedUsers = sgGeneral.add(new StringListSetting.Builder()
        .name("allowed-users")
        .description("Discord user ids allowed to run commands. EMPTY MEANS NOBODY — a slash command is visible to your whole server, so this list is the only thing between it and your account.")
        .defaultValue(List.of())
        .build());

    private final Setting<NotifySettings.Quality> quality = sgGeneral.add(
        new EnumSetting.Builder<NotifySettings.Quality>()
            .name("screenshot-quality")
            .description("Low 854px, Medium 1280px, High 1920px.")
            .defaultValue(NotifySettings.Quality.Medium)
            .build());

    // --- runtime, all null while the module is off ---

    /** Read once on the submitting thread and passed into any task that runs off the
     *  client thread — {@link #onDeactivate} nulls it, and a task that re-reads the field
     *  can find it gone mid-flight. */
    private volatile DiscordRest rest;
    private BotTransport botTransport;
    private volatile DiscordGateway gateway;
    private GameScreenshotSource screenshotSource;
    private AlertNotifier commandNotifier;
    private CommandExecutor executor;
    private ScheduledExecutorService timers;

    private volatile String applicationId;
    private volatile boolean commandsRegistered;

    /**
     * Snapshot of {@link #allowedUsers}, rebuilt on the client thread and read by
     * {@link #handleInteraction} on the socket callback thread.
     *
     * <p>The live setting must not be read off the client thread. {@code Setting.value}
     * is not volatile, and {@code StringListSetting.load()} mutates the live list in
     * place — {@code get().clear()} followed by {@code get().add(...)} — so a config
     * reload concurrent with an interaction can throw ConcurrentModificationException
     * straight into {@code onText}'s catch. That is a command that silently never
     * happened, in the one place where silence is least acceptable.
     *
     * <p>Null means no snapshot has been taken yet, which {@link #handleInteraction}
     * reads as "deny". This is the security boundary; it fails closed.
     */
    private volatile CommandAuthorizer authorizer;

    /** What {@link #authorizer} was built from, so the tick only rebuilds on a real edit. */
    private List<String> authorizerSource = List.of();

    /**
     * Last time each user id cost the operator an unauthorised-access alert.
     *
     * <p>Touched only from {@link #alertUnauthorised}, which runs on a MeteorExecutor
     * worker — a pool, so two refusals can be in flight on two threads at once. The
     * check and the update are therefore one atomic {@code compute} rather than a read
     * followed by a write: get-then-put would let both threads see "nothing recent" and
     * both post, which is exactly the flood the throttle exists to stop.
     */
    private final ConcurrentHashMap<String, Long> unauthorisedAlerts = new ConcurrentHashMap<>();

    private ScheduledFuture<?> pendingResume;
    private volatile ServerInfo lastServer;

    /**
     * Bumped by every activation and every deactivation. Asynchronous work captures the
     * value it started under and does nothing if it no longer matches.
     *
     * <p>Without it, two things go wrong that {@code isActive()} alone cannot see: a
     * token check still in flight hands a live socket to a module that is already off,
     * and a fatal reported by a previous connection tears down the session the operator
     * has since started.
     */
    private final AtomicInteger generation = new AtomicInteger();

    /** When the last channel-post rejection was reported. Written from worker threads —
     *  several alerts can be in flight at once — so the throttle is a CAS, not a read
     *  and a write. */
    private final AtomicLong lastPostFailureMs = new AtomicLong();

    public SmoleBot() {
        super(SmoleAddon.CATEGORY, "smole-bot",
            "A Discord bot that reports what the client is doing and takes commands back.");

        // DO NOT REMOVE. This is not a preference; it is what makes remote recovery
        // possible at all. Meteor's Modules.onGameLeft calls onDeactivate() on every
        // active module that has not set this flag, and Module.toggle() gates both
        // onActivate() and onDeactivate() behind `runInMainMenu || Utils.canUpdate()`,
        // where canUpdate() is `mc.world != null && mc.player != null`. Without the flag:
        //   - every disconnect (/disconnect, a kick, a timeout) tears the bot down —
        //     gateway stopped, timers shut down, rest nulled — exactly when it is needed;
        //   - /reconnect cannot work, because CommandExecutor.reconnect() disconnects and
        //     hands the reconnect to scheduleReconnect(), which schedules it on `timers`
        //     three seconds out, and timers.shutdownNow() cancels it two ticks later;
        //   - enabling the module from the title screen does nothing, because toggle()
        //     skips onActivate();
        //   - onFatal's toggle() at the title screen flips `active` to false without ever
        //     running onDeactivate(), leaking the gateway's scheduler thread.
        // The cost is that this module must be safe with no world and no player — see
        // onActivate, onTick and HostImpl, all of which are written for that.
        runInMainMenu = true;
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onActivate() {
        int myGeneration = generation.incrementAndGet();

        if (token.get().isBlank()) {
            tell(true, "smole-bot: set bot-token first.");
            toggle();
            return;
        }

        applicationId = null;
        commandsRegistered = false;
        lastServer = null;
        unauthorisedAlerts.clear();
        // A fresh activation is exactly when the operator is watching, so do not make
        // them wait out a window opened by the previous one.
        lastPostFailureMs.set(0L);
        // Before anything can serve an interaction: the socket only ever reads the
        // snapshot, so it has to exist before the gateway does.
        refreshAuthorizer();

        screenshotSource = new GameScreenshotSource(mc, SHOT_DEADLINE_MS);
        rest = new DiscordRest(token.get());
        botTransport = new BotTransport(rest, failure -> reportPostFailure(myGeneration, failure));
        commandNotifier = buildNotifier();
        executor = new CommandExecutor(mc, new HostImpl());
        timers = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "smole-bot-timers");
            thread.setDaemon(true);
            return thread;
        });

        // The token check runs off-thread: it is a network round trip, and it is what
        // turns a bad token into one readable line rather than a silent dead bot.
        DiscordRest currentRest = rest;
        MeteorExecutor.execute(() -> {
            String id = currentRest.applicationId();
            mc.execute(() -> {
                // Back on the client thread, where onActivate and onDeactivate also run,
                // so this cannot interleave with a toggle. A check on the worker thread
                // could not promise that: it would always leave a window after itself.
                if (generation.get() != myGeneration || !isActive()) return;

                if (id == null) {
                    tell(true, "smole-bot: Discord rejected the token.");
                    toggle();
                    return;
                }
                applicationId = id;
                gateway = new DiscordGateway(token.get(), new GatewayListener(myGeneration));
                gateway.start();
            });
        });
    }

    @Override
    public void onDeactivate() {
        generation.incrementAndGet();

        if (gateway != null) gateway.stop();
        if (timers != null) timers.shutdownNow();
        gateway = null;
        timers = null;
        pendingResume = null;
        commandNotifier = null;
        executor = null;
        // Cancel before dropping the reference: a capture queued by SuperMiner's notifier
        // is driven by our tick, so nulling the field without cancelling strands it — the
        // callback never fires, the notifier's capture slot never clears, and the alert is
        // silently never sent. AlertNotifier promises the opposite.
        if (screenshotSource != null) screenshotSource.cancel();
        screenshotSource = null;
        botTransport = null;
        rest = null;
        applicationId = null;
        commandsRegistered = false;
        // Fails closed: an interaction still in flight finds no snapshot and is denied.
        authorizer = null;
        authorizerSource = List.of();
        unauthorisedAlerts.clear();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (screenshotSource != null) screenshotSource.tick(System.currentTimeMillis());
        // Remembered while we still have it, so /reconnect works from the main menu.
        if (mc.getCurrentServerEntry() != null) lastServer = mc.getCurrentServerEntry();
        refreshAuthorizer();
    }

    /**
     * Client thread only. Re-snapshots the allowlist, but only when it actually changed —
     * the common case is a reference comparison and a list equals over a handful of
     * short strings, not twenty set rebuilds a second.
     *
     * <p>This is the only place {@link #allowedUsers} is read. See {@link #authorizer}
     * for why nothing else may read it.
     */
    private void refreshAuthorizer() {
        List<String> live = allowedUsers.get();
        if (live == null) live = List.of();
        if (authorizer != null && authorizerSource.equals(live)) return;
        authorizerSource = new ArrayList<>(live);
        authorizer = new CommandAuthorizer(authorizerSource);
    }

    // ------------------------------------------------------------------- reporting

    /**
     * Chat when there is a chat to write to, the log otherwise.
     *
     * <p>Meteor's {@code ChatUtils.sendMsg} returns early while {@code mc.world} is null,
     * so every line it is handed at the title screen is dropped on the floor. With
     * {@code runInMainMenu} set (see the constructor) this module spends real time in
     * exactly that state — and the title screen is precisely where a rejected token, a
     * failed command registration and a fatal gateway error are most likely to be
     * reported. Without the fallback those lines would exist nowhere at all.
     *
     * <p>Client thread only, like every caller.
     */
    private void tell(boolean error, String format, Object... args) {
        if (mc.world != null) {
            if (error) ChatUtils.error(format, args);
            else ChatUtils.info(format, args);
            return;
        }
        String line = args.length == 0 ? format : String.format(Locale.ROOT, format, args);
        if (error) SmoleAddon.LOG.warn(line);
        else SmoleAddon.LOG.info(line);
    }

    /**
     * A channel post Discord refused, brought back to the one place the operator is
     * certainly looking: the game.
     *
     * <p>Every alert and every {@code /status} travels this path, so a channel the bot
     * cannot post to would otherwise present as total silence — the module enabled, the
     * commands answering, and nothing ever arriving. It is throttled to one line a
     * minute because the cause is invariably permanent (a wrong id, a missing
     * permission) and every queued alert would repeat it.
     *
     * <p>Called from a worker thread — see {@link BotTransport}.
     */
    private void reportPostFailure(int generationAtStart, String failure) {
        long now = System.currentTimeMillis();
        long last = lastPostFailureMs.get();
        if (now - last < POST_FAILURE_WINDOW_MS) return;
        if (!lastPostFailureMs.compareAndSet(last, now)) return;

        mc.execute(() -> {
            if (generation.get() != generationAtStart || !isActive()) return;
            tell(true, "smole-bot: Discord refused the channel post — %s. "
                + "Check channel-id and that the bot may post there.", failure);
        });
    }

    // ------------------------------------------------------- what SuperMiner needs

    /** Shared so a single capture state machine serves both alerts and commands. */
    public ScreenshotSource screenshots() {
        return screenshotSource;
    }

    public AlertNotifier.Transport transport() {
        return botTransport;
    }

    /** Blank until there is somewhere to post; a blank URL makes the dispatcher drop. */
    public String channelEndpoint() {
        String id = resolvedChannelId();
        if (id.isEmpty() || rest == null) return "";
        return DiscordRest.channelEndpoint(id);
    }

    /** The channel snowflake, however it was pasted in — see {@link ChannelId}. Blank
     *  when the setting holds nothing that could be one. */
    private String resolvedChannelId() {
        return ChannelId.parse(channelId.get());
    }

    public AlertNotifier.ImageQuality imageQuality() {
        return quality.get().toImageQuality();
    }

    // ------------------------------------------------------------------- gateway

    private final class GatewayListener implements DiscordGateway.Listener {

        private final int generationAtStart;

        private GatewayListener(int generationAtStart) {
            this.generationAtStart = generationAtStart;
        }

        @Override
        public void onReady(List<String> guildIds) {
            if (stale()) return;
            if (commandsRegistered) return;
            commandsRegistered = true;
            DiscordRest currentRest = rest;
            if (currentRest == null) return;
            MeteorExecutor.execute(() -> registerCommands(currentRest, guildIds));
        }

        @Override
        public void onInteraction(String json) {
            if (stale()) return;
            handleInteraction(json);
        }

        @Override
        public void onFatal(String reason) {
            mc.execute(() -> {
                if (stale()) return;
                tell(true, "smole-bot: %s", reason);
                if (isActive()) toggle();
            });
        }

        /**
         * A callback from a connection that belongs to a previous activation must not
         * touch the current one.
         */
        private boolean stale() {
            return generation.get() != generationAtStart;
        }
    }

    private void registerCommands(DiscordRest currentRest, List<String> guildIds) {
        String appId = applicationId;
        if (appId == null) return;

        String catalog = CommandCatalog.json();
        if (guildIds == null || guildIds.isEmpty()) {
            // Global registration propagates for up to an hour; say so rather than
            // leaving someone to wonder why nothing appeared.
            boolean ok = currentRest.registerGlobalCommands(appId, catalog);
            mc.execute(() -> tell(!ok, ok
                ? "smole-bot: commands registered globally — they can take up to an hour to appear."
                : "smole-bot: could not register commands."));
            return;
        }

        int registered = 0;
        for (String guildId : guildIds) {
            if (currentRest.registerGuildCommands(appId, guildId, catalog)) registered++;
        }
        int total = registered;
        mc.execute(() -> tell(false, "smole-bot: connected, commands registered in %d server(s).", total));
    }

    // -------------------------------------------------------------- interactions

    private void handleInteraction(String json) {
        BotCommand cmd = InteractionParser.parse(json);
        if (cmd == null) return;

        // Captured once, here, and passed down to every task below. onDeactivate nulls
        // both of these fields; a task that re-read them mid-flight would find them gone
        // and leave the interaction on "thinking" until Discord expires it fifteen
        // minutes later. The design promises the opposite: the reply is still sent.
        DiscordRest currentRest = rest;
        String appId = applicationId;
        if (currentRest == null) return;

        // The client-thread snapshot, never the live setting — see the field. A null
        // snapshot denies: this is the security boundary and it fails closed.
        CommandAuthorizer snapshot = authorizer;
        boolean allowed = snapshot != null && snapshot.isAllowed(cmd.userId());

        // Two worker tasks, not one — but the ordering the acknowledgement needs is not
        // the executor's to provide. acknowledge() blocks until Discord has answered, so
        // it has already completed before either task that edits the reply is even
        // created. That ordering is load-bearing: Discord rejects an edit to an
        // interaction it has not seen deferred.
        MeteorExecutor.execute(() -> {
            // Always ephemeral. A slash command is visible to the whole guild, and the
            // reply is an acknowledgement addressed to whoever typed it — "SuperMiner
            // started.", "Screenshot posted to the channel." Broadcasting those turns a
            // shared channel into a log of one person's keystrokes. What the channel is
            // for is the content itself: the status embed and the screenshots, which
            // HostImpl posts there directly and which everyone can see.
            currentRest.acknowledge(cmd.interactionId(), cmd.token(), true);

            if (!allowed) {
                reply(currentRest, appId, cmd, CommandReply.text(
                    "You are not on this client's allowlist."));
                alertUnauthorised(currentRest, cmd);
                return;
            }

            mc.execute(() -> {
                CommandExecutor current = executor;
                CommandReply result = current == null
                    ? CommandReply.text("The bot was switched off mid-command.")
                    : current.execute(cmd);
                MeteorExecutor.execute(() -> reply(currentRest, appId, cmd, result));
            });
        });
    }

    /** Both the client and the application id arrive as parameters, captured before the
     *  worker was submitted: see {@link #handleInteraction}. Do not re-read the fields. */
    private void reply(DiscordRest currentRest, String appId, BotCommand cmd, CommandReply result) {
        if (appId == null || currentRest == null) return;

        // Ephemerality was fixed by the acknowledgement; the edit only carries content.
        JsonObject body = new JsonObject();
        body.addProperty("content", result.content());
        currentRest.editOriginal(appId, cmd.token(), "application/json",
            body.toString().getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Somebody else reaching for these commands is itself worth knowing about — but at
     * most once a minute per user.
     *
     * <p>The ephemeral refusal to the sender stays unthrottled: it costs one call and is
     * the sender's own doing. This one costs an extra channel post and a worker blocked
     * on it for up to twenty seconds, and a slash command is visible to the whole guild,
     * so without the window anyone in it could flood the operator's channel and the
     * pool at will.
     *
     * <p>{@code channelId.get()} is read off the client thread here. Unlike the
     * allowlist it is a String field: a reference read cannot tear, and
     * {@code StringSetting.load()} assigns a new String rather than mutating one in
     * place, so the worst case is one interaction's worth of staleness.
     */
    private void alertUnauthorised(DiscordRest currentRest, BotCommand cmd) {
        String id = resolvedChannelId();
        if (id.isEmpty()) return;
        if (!claimAlertSlot(cmd.userId(), System.currentTimeMillis())) return;
        JsonObject body = new JsonObject();
        body.addProperty("content", "Refused /" + cmd.name() + " from "
            + (cmd.userName().isEmpty() ? "unknown" : cmd.userName())
            + " (" + cmd.userId() + ") — not on the allowlist.");
        currentRest.postToChannel(id, "application/json",
            body.toString().getBytes(StandardCharsets.UTF_8));
    }

    /**
     * True at most once per user per {@link #UNAUTHORISED_ALERT_WINDOW_MS}.
     *
     * <p>Runs on a MeteorExecutor worker, and the pool has more than one thread, so the
     * decision and the timestamp it is based on are a single atomic
     * {@link ConcurrentHashMap#compute} — the remapping function runs at most once per
     * call under the bin lock, so exactly one of two simultaneous refusals from the same
     * user can set the flag.
     */
    private boolean claimAlertSlot(String userId, long nowMs) {
        String key = userId == null ? "" : userId;
        if (unauthorisedAlerts.size() > UNAUTHORISED_ALERT_MAX_TRACKED) {
            unauthorisedAlerts.values()
                .removeIf(last -> nowMs - last >= UNAUTHORISED_ALERT_WINDOW_MS);
        }
        boolean[] claimed = {false};
        unauthorisedAlerts.compute(key, (k, last) -> {
            if (last != null && nowMs - last < UNAUTHORISED_ALERT_WINDOW_MS) return last;
            claimed[0] = true;
            return nowMs;
        });
        return claimed[0];
    }

    // ------------------------------------------------------------ command support

    private final class HostImpl implements CommandExecutor.Host {

        @Override
        public CommandExecutor.PostResult postStatus() {
            if (mc.player == null) return CommandExecutor.PostResult.NOT_IN_GAME;
            SuperMiner miner = Modules.get().get(SuperMiner.class);
            NotifyEvent event = NotifyEvent.of(NotifyKind.STATUS, "Status on request",
                    String.format(Locale.ROOT, "%.1f HP · %.0f food",
                        mc.player.getHealth(),
                        (float) mc.player.getHungerManager().getFoodLevel()))
                .withFields(miner == null ? List.of() : miner.statusFields());
            return postNow(event, false);
        }

        @Override
        public CommandExecutor.PostResult postSnapshot(boolean inventory) {
            if (mc.player == null) return CommandExecutor.PostResult.NOT_IN_GAME;
            return postNow(NotifyEvent.of(NotifyKind.STATUS, "Screenshot", ""), inventory);
        }

        @Override
        public void schedulePause(int minutes) {
            cancelPause();
            ScheduledExecutorService scheduler = timers;
            if (scheduler == null) return;
            try {
                pendingResume = scheduler.schedule(() -> mc.execute(() -> {
                    SuperMiner miner = Modules.get().get(SuperMiner.class);
                    if (miner != null && !miner.isActive()) miner.toggle();
                }), minutes, TimeUnit.MINUTES);
            } catch (Exception ignored) {
                // Shutting down; the module is going away anyway.
            }
        }

        @Override
        public void cancelPause() {
            ScheduledFuture<?> pending = pendingResume;
            pendingResume = null;
            if (pending != null) pending.cancel(false);
        }

        @Override
        public ServerInfo lastServer() {
            return lastServer;
        }

        @Override
        public void scheduleReconnect(ServerInfo server) {
            ScheduledExecutorService scheduler = timers;
            if (scheduler == null || server == null) return;
            try {
                scheduler.schedule(() -> mc.execute(() -> ConnectScreen.connect(
                        new TitleScreen(), mc, ServerAddress.parse(server.address), server, false, null)),
                    RECONNECT_DELAY_MS, TimeUnit.MILLISECONDS);
            } catch (Exception ignored) {
                // Shutting down.
            }
        }
    }

    /** Client thread only — every caller is a {@link HostImpl} method. */
    private CommandExecutor.PostResult postNow(NotifyEvent event, boolean inventory) {
        // Checked before the endpoint is built, because channelEndpoint() folds an unset
        // channel-id and a torn-down rest client into the same blank string, and those
        // two want very different messages back. Note this asks whether the setting
        // yields a snowflake, not whether it is non-empty: "#general" is filled in and
        // still nowhere to post.
        if (resolvedChannelId().isEmpty()) return CommandExecutor.PostResult.NO_CHANNEL;

        AlertNotifier notifier = commandNotifier;
        String url = channelEndpoint();
        // Unreachable from a command in practice: onDeactivate nulls `executor` and
        // `commandNotifier` in one pass on the client thread, and CommandExecutor only
        // ever runs while `executor` is non-null on that same thread. Guarded anyway.
        if (notifier == null || url.isBlank()) return CommandExecutor.PostResult.NOT_IN_GAME;

        notifier.postNow(event, commandConfig(url, inventory), imageQuality(),
            System.currentTimeMillis());
        return CommandExecutor.PostResult.POSTED;
    }

    /**
     * The config for a command-driven post. {@code enabled} and the mention are
     * irrelevant — {@link AlertNotifier#postNow} consults neither — so this only has to
     * say where it goes and whether a frame comes with it.
     */
    private AlertDispatcher.Config commandConfig(String url, boolean inventory) {
        return new AlertDispatcher.Config(url, "", Severity.CRITICAL,
            EnumSet.allOf(NotifyKind.class), true, true, inventory, 0);
    }

    private AlertNotifier buildNotifier() {
        return new AlertNotifier(
            new AlertDispatcher(),
            screenshotSource,
            botTransport,
            new AlertNotifier.Context() {
                @Override
                public List<String> chatContext(int lines) {
                    // Command replies carry no chat context; SuperMiner's own notifier
                    // is what attaches it to alerts.
                    return List.of();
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
                    return Instant.now().toString();
                }
            },
            MeteorExecutor::execute,
            () -> "smole" + Long.toHexString(ThreadLocalRandom.current().nextLong()));
    }
}
