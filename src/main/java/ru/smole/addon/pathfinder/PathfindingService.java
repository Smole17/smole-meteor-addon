package ru.smole.addon.pathfinder;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Owns a single daemon worker thread that runs one pathfinding job at a time.
 * The main thread bumps a generation before submitting; the worker posts its
 * result back (via mc.execute in SuperMiner) tagged with that generation, and
 * the main thread drops any result whose generation is stale. requestStop lets
 * the A* loop bail early (volatile flag polled via isStopRequested()).
 */
public final class PathfindingService {
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "SmoleAddon-Pathfinder");
        t.setDaemon(true);
        return t;
    });
    private volatile int generation = 0;
    private volatile boolean stopRequested = false;
    private volatile boolean busy = false;

    public int bumpGeneration() { stopRequested = false; return ++generation; }
    public boolean isCurrent(int gen) { return gen == generation; }
    public void requestStop() { stopRequested = true; }
    public boolean isStopRequested() { return stopRequested; }
    public boolean isBusy() { return busy; }

    public void submit(Runnable job) {
        busy = true;
        executor.execute(() -> {
            try { job.run(); } finally { busy = false; }
        });
    }

    public void shutdown() { requestStop(); executor.shutdownNow(); }
}
