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
     * failed, timed out, or was cancelled. That is the contract that keeps the delivery
     * invariant: a missing picture must degrade the message to text, never cancel it.
     *
     * <p>Called on the client thread.
     */
    void request(boolean withInventory, BiConsumer<Frame, Frame> callback);

    /** Drive deadlines. Called once per client tick by the module, on the client
     *  thread. */
    default void tick(long nowMs) {}

    /**
     * Stop driving and settle every outstanding promise, because {@link #tick} is about
     * to stop being called — the module is deactivating.
     *
     * <p>An implementation must invoke every in-flight and queued callback exactly once
     * with {@code (null, null)}, so each stranded event still sends as text instead of
     * being silently dropped, and must leave itself reusable for a later activation.
     * A source that never defers has nothing outstanding and needs no body.
     */
    default void cancel() {}
}
