package ru.smole.addon.feature.superminer.notify;

import java.util.function.BiConsumer;

public interface ScreenshotSource {

    record Frame(int[] argb, int width, int height) {}

    void request(boolean withInventory, BiConsumer<Frame, Frame> callback);

    default void tick(long nowMs) {}

    default void cancel() {}
}
