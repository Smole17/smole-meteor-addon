package ru.smole.addon.desktop;

import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import ru.smole.addon.SmoleAddon;
import ru.smole.addon.desktop.DesktopCommand.Os;

/**
 * Fires a native OS notification, at most once per {@link #DEBOUNCE_MS}.
 *
 * <p>The launcher is injected so the decision half of this class is testable without
 * spawning anything; {@link #createDefault()} supplies the {@code ProcessBuilder} one.
 */
public final class DesktopNotifier {

    /**
     * One staff check, one toast. {@code FailsafeArbiter.poll} clears its queue on
     * commit but arms no cooldown, and under {@code AlertOnly} the miner keeps mining —
     * so a persisting condition, someone standing on you, re-commits indefinitely.
     *
     * <p>Matches {@code NotifyKind.FAILSAFE}'s {@code minIntervalMs} (60 000 ms)
     * deliberately: the desktop toast and the Discord alert report the same underlying
     * event, so they should report it at the same rate rather than the desktop channel
     * replaying a sound six times for every one Discord message.
     */
    public static final long DEBOUNCE_MS = 60_000L;

    /**
     * Bounded and discarding: a burst must never be able to leave fifty PowerShell
     * processes queued behind a slow one. Daemon, so it can never hold the JVM open.
     */
    private static final ThreadPoolExecutor POOL = new ThreadPoolExecutor(
        0, 1, 30L, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(4),
        runnable -> {
            Thread t = new Thread(runnable, "smole-desktop-notify");
            t.setDaemon(true);
            return t;
        },
        new ThreadPoolExecutor.DiscardPolicy());

    private final Os os;
    private final Consumer<List<String>> launcher;

    private boolean everFired;
    private long lastFiredMs;

    public DesktopNotifier(Os os, Consumer<List<String>> launcher) {
        this.os = os;
        this.launcher = launcher;
    }

    public static DesktopNotifier createDefault() {
        return new DesktopNotifier(
            DesktopCommand.detect(System.getProperty("os.name")),
            DesktopNotifier::spawn);
    }

    public void fire(String title, String body, long nowMs) {
        // The window is only consulted, never advanced, by a suppressed call: a detector
        // firing every tick would otherwise hold its own gate shut forever.
        if (everFired && nowMs - lastFiredMs < DEBOUNCE_MS) return;

        List<String> argv = DesktopCommand.argv(os, title, body);
        if (argv.isEmpty()) return;

        everFired = true;
        lastFiredMs = nowMs;
        launcher.accept(argv);
    }

    /** Forget the window — call on module toggle. */
    public void reset() {
        everFired = false;
        lastFiredMs = 0L;
    }

    private static void spawn(List<String> argv) {
        POOL.execute(() -> {
            try {
                new ProcessBuilder(argv)
                    // Not redirectErrorStream, which merely merges the two: without a
                    // real DISCARD, PowerShell fills a pipe nobody reads and blocks.
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
                // Deliberately no waitFor: the game tick never waits on a process.
            } catch (Exception e) {
                // warn, not debug — a Minecraft client logs at INFO, so a debug line here
                // would make this an invisible failure.
                SmoleAddon.LOG.warn("[SuperMiner] desktop notification failed: {}", e.toString());
            }
        });
    }
}
