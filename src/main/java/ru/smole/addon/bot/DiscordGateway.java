package ru.smole.addon.bot;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import ru.smole.addon.SmoleAddon;

/**
 * Owns a socket, a scheduler and a backoff, and does exactly what
 * {@link GatewayProtocol} tells it to. No decision is taken here.
 *
 * <p><b>Single use.</b> {@link #stop()} shuts the scheduler down for good; the owning
 * module builds a new instance every time it is enabled. That is simpler than making a
 * restartable object out of one that only ever restarts on a module toggle.
 */
public final class DiscordGateway {

    public interface Listener {
        void onReady(List<String> guildIds);
        void onInteraction(String json);
        /** Terminal: the operator must fix something. Never followed by a reconnect. */
        void onFatal(String reason);
    }

    private static final String DEFAULT_URL = "wss://gateway.discord.gg/?v=10&encoding=json";
    private static final String RESUME_QUERY = "/?v=10&encoding=json";

    private final GatewayProtocol protocol;
    private final Listener listener;
    private final Backoff backoff = new Backoff(2_000L, 120_000L);

    private final ScheduledExecutorService scheduler =
        Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "smole-bot-gateway");
            thread.setDaemon(true);
            return thread;
        });

    private final HttpClient http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .build();

    private final AtomicBoolean running = new AtomicBoolean();

    private volatile WebSocket socket;
    private volatile ScheduledFuture<?> heartbeat;

    public DiscordGateway(String token, Listener listener) {
        this.protocol = new GatewayProtocol(token);
        this.listener = listener;
    }

    public void start() {
        if (!running.compareAndSet(false, true)) return;
        connect(DEFAULT_URL);
    }

    public void stop() {
        running.set(false);
        cancelHeartbeat();
        WebSocket open = socket;
        socket = null;
        if (open != null) {
            try {
                open.abort();
            } catch (Exception ignored) {
                // Closing a socket that is already gone is not news.
            }
        }
        scheduler.shutdownNow();
    }

    private void connect(String url) {
        if (!running.get()) return;
        try {
            http.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .buildAsync(URI.create(url), new Handler())
                .whenComplete((ws, error) -> {
                    if (error != null) {
                        SmoleAddon.LOG.debug("Discord gateway: connect to {} failed", url, error);
                        scheduleReconnect(DEFAULT_URL);
                    } else {
                        socket = ws;
                    }
                });
        } catch (Exception e) {
            SmoleAddon.LOG.debug("Discord gateway: could not start a connection", e);
            scheduleReconnect(DEFAULT_URL);
        }
    }

    private void scheduleReconnect(String url) {
        if (!running.get()) return;
        long delay = backoff.nextDelayMs();
        SmoleAddon.LOG.debug("Discord gateway: reconnecting to {} in {} ms", url, delay);
        try {
            scheduler.schedule(() -> connect(url), delay, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
            // The scheduler is shut down, which means stop() won the race. Nothing to do.
        }
    }

    private void apply(List<GatewayProtocol.Action> actions) {
        for (GatewayProtocol.Action action : actions) {
            if (action instanceof GatewayProtocol.Action.Send send) {
                WebSocket open = socket;
                if (open != null) open.sendText(send.json(), true);
            } else if (action instanceof GatewayProtocol.Action.ScheduleHeartbeat schedule) {
                startHeartbeat(schedule.intervalMs());
            } else if (action instanceof GatewayProtocol.Action.Ready ready) {
                backoff.reset();
                listener.onReady(ready.guildIds());
            } else if (action instanceof GatewayProtocol.Action.Interaction interaction) {
                listener.onInteraction(interaction.json());
            } else if (action instanceof GatewayProtocol.Action.ReconnectResume) {
                String url = protocol.resumeUrl();
                reopen(url == null ? DEFAULT_URL : url + RESUME_QUERY);
            } else if (action instanceof GatewayProtocol.Action.ReconnectFresh) {
                reopen(DEFAULT_URL);
            } else if (action instanceof GatewayProtocol.Action.FatalStop fatal) {
                running.set(false);
                cancelHeartbeat();
                listener.onFatal(fatal.reason());
            }
        }
    }

    private void reopen(String url) {
        cancelHeartbeat();
        WebSocket open = socket;
        socket = null;
        if (open != null) {
            try {
                open.abort();
            } catch (Exception ignored) {
                // Already gone.
            }
        }
        scheduleReconnect(url);
    }

    private void startHeartbeat(long intervalMs) {
        cancelHeartbeat();
        // Discord asks for jitter on the first beat so that a fleet of clients coming
        // back from an outage does not arrive in lockstep. Half an interval is enough.
        long first = Math.max(1L, intervalMs / 2L);
        try {
            heartbeat = scheduler.scheduleAtFixedRate(
                () -> apply(protocol.onHeartbeatDue()), first, intervalMs, TimeUnit.MILLISECONDS);
        } catch (Exception ignored) {
            // Shut down mid-flight; stop() has already taken over.
        }
    }

    private void cancelHeartbeat() {
        ScheduledFuture<?> current = heartbeat;
        heartbeat = null;
        if (current != null) current.cancel(false);
    }

    /** All four callbacks are confined to the HTTP client's executor. */
    private final class Handler implements WebSocket.Listener {

        private final FrameAccumulator frames = new FrameAccumulator();

        @Override
        public void onOpen(WebSocket ws) {
            socket = ws;
            frames.reset();
            ws.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            ws.request(1);
            String message = frames.accept(data, last);
            if (message != null) {
                try {
                    apply(protocol.onMessage(message));
                } catch (Throwable t) {
                    SmoleAddon.LOG.debug("Discord gateway: handling a message failed", t);
                }
            }
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
            SmoleAddon.LOG.debug("Discord gateway: closed {} {}", statusCode, reason);
            try {
                apply(protocol.onClose(statusCode, reason));
            } catch (Throwable t) {
                SmoleAddon.LOG.debug("Discord gateway: handling a close failed", t);
            }
            return null;
        }

        @Override
        public void onError(WebSocket ws, Throwable error) {
            SmoleAddon.LOG.debug("Discord gateway: socket error", error);
            reopen(DEFAULT_URL);
        }
    }
}
