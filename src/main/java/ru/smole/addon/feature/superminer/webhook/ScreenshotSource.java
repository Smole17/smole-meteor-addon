package ru.smole.addon.feature.superminer.webhook;

import java.util.function.BiConsumer;

/**
 * Where a frame comes from. An interface rather than a concrete class so the notifier
 * — which owns the queue and the eviction policy, the parts worth testing — can be
 * exercised against a fake instead of a running client.
 */
public interface ScreenshotSource {

    /** A captured frame: ARGB pixels, row-major. */
    record Frame(int[] argb, int width, int height) {}

    /**
     * Request a capture. The callback receives the game frame and, when asked for and
     * available, the inventory frame.
     *
     * <p><b>The callback is always invoked exactly once</b>, with nulls when capture
     * failed or timed out. That is the contract that keeps the delivery invariant: a
     * missing picture must degrade the message to text, never cancel it.
     */
    void request(boolean withInventory, BiConsumer<Frame, Frame> callback);

    /** Drive deadlines. Called once per client tick by the module. */
    default void tick(long nowMs) {}
}
