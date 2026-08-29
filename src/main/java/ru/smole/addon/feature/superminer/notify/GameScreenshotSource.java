package ru.smole.addon.feature.superminer.notify;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BiConsumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Screenshot;
import ru.smole.addon.SmoleAddon;

public final class GameScreenshotSource implements ScreenshotSource {

    private enum Stage {
        IDLE, GAME_REQUESTED, GAME_PENDING, INVENTORY_WAIT, INVENTORY_REQUESTED, INVENTORY_PENDING
    }

    private static final long INVENTORY_SETTLE_TICKS = 2;
    private static final int MAX_QUEUED = 4;

    private record QueuedRequest(boolean withInventory, BiConsumer<Frame, Frame> callback) {}

    private final Minecraft mc;
    private final long deadlineMs;

    private final Queue<QueuedRequest> queue = new ConcurrentLinkedQueue<>();

    private Stage stage = Stage.IDLE;
    private BiConsumer<Frame, Frame> callback;
    private boolean wantInventory;
    private long startedMs;
    private long tickCounter;
    private long inventoryOpenedAtTick;
    private boolean inventoryOpenedByUs;
    private Frame gameFrame;
    private boolean gameArrived;
    private Frame inventoryFrame;
    private boolean inventoryArrived;
    private long generation;
    private boolean draining;

    public GameScreenshotSource(Minecraft mc, long deadlineMs) {
        this.mc = mc;
        this.deadlineMs = deadlineMs;
    }

    @Override
    public void request(boolean withInventory, BiConsumer<Frame, Frame> callback) {
        if (draining) {
            callback.accept(null, null);
            return;
        }
        if (queue.size() >= MAX_QUEUED) {
            QueuedRequest evicted = queue.poll();
            if (evicted != null) evicted.callback().accept(null, null);
        }
        queue.add(new QueuedRequest(withInventory, callback));
    }

    @Override
    public void tick(long nowMs) {
        tickCounter++;

        if (stage != Stage.IDLE && nowMs - startedMs >= deadlineMs) {
            closeInventory();
            finish(gameFrame, inventoryFrame);
            return;
        }

        try {
            switch (stage) {
                case IDLE -> pollQueue(nowMs);
                case GAME_REQUESTED -> requestGame();
                case GAME_PENDING -> afterGame();
                case INVENTORY_WAIT -> afterInventoryWait();
                case INVENTORY_REQUESTED -> requestInventory();
                case INVENTORY_PENDING -> afterInventory();
            }
        } catch (Throwable t) {
            SmoleAddon.LOG.debug("SuperMiner notify: screenshot capture failed", t);
            closeInventory();
            finish(gameFrame, null);
        }
    }

    private void pollQueue(long nowMs) {
        QueuedRequest req = queue.poll();
        if (req == null) return;
        generation++;
        callback = req.callback();
        wantInventory = req.withInventory();
        startedMs = nowMs;
        gameFrame = null;
        gameArrived = false;
        inventoryFrame = null;
        inventoryArrived = false;
        inventoryOpenedByUs = false;
        stage = Stage.GAME_REQUESTED;
    }

    private void requestGame() {
        long gen = generation;
        Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), image -> {
            try (NativeImage img = image) {
                if (gen != generation) return;
                try {
                    gameFrame = new Frame(img.getPixels(), img.getWidth(), img.getHeight());
                } catch (Throwable t) {
                    SmoleAddon.LOG.debug("SuperMiner notify: game frame copy failed", t);
                } finally {
                    gameArrived = true;
                }
            }
        });
        stage = Stage.GAME_PENDING;
    }

    private void afterGame() {
        if (!gameArrived) return;
        if (!wantInventory || mc.gui.screen() != null || mc.player == null) {
            finish(gameFrame, null);
            return;
        }
        mc.gui.setScreen(new InventoryScreen(mc.player));
        inventoryOpenedByUs = true;
        inventoryOpenedAtTick = tickCounter;
        stage = Stage.INVENTORY_WAIT;
    }

    private void afterInventoryWait() {
        if (tickCounter - inventoryOpenedAtTick < INVENTORY_SETTLE_TICKS) return;
        stage = Stage.INVENTORY_REQUESTED;
    }

    private void requestInventory() {
        if (!inventoryOpenedByUs || !(mc.gui.screen() instanceof InventoryScreen)) {
            closeInventory();
            finish(gameFrame, null);
            return;
        }
        long gen = generation;
        Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), image -> {
            try (NativeImage img = image) {
                if (gen != generation) return;
                try {
                    inventoryFrame = new Frame(img.getPixels(), img.getWidth(), img.getHeight());
                } catch (Throwable t) {
                    SmoleAddon.LOG.debug("SuperMiner notify: inventory frame copy failed", t);
                } finally {
                    inventoryArrived = true;
                }
            }
        });
        stage = Stage.INVENTORY_PENDING;
    }

    private void afterInventory() {
        if (!inventoryArrived) return;
        closeInventory();
        finish(gameFrame, inventoryFrame);
    }

    @Override
    public void cancel() {
        if (draining) return;
        draining = true;
        try {
            closeInventory();
            completeQuietly(() -> finish(null, null));

            QueuedRequest req;
            while ((req = queue.poll()) != null) {
                QueuedRequest r = req;
                completeQuietly(() -> r.callback().accept(null, null));
            }
        } finally {
            draining = false;
        }
    }

    private static void completeQuietly(Runnable completion) {
        try {
            completion.run();
        } catch (Throwable t) {
            SmoleAddon.LOG.debug("SuperMiner notify: cancelled capture callback threw", t);
        }
    }

    private void closeInventory() {
        if (inventoryOpenedByUs) {
            inventoryOpenedByUs = false;
            if (mc.gui.screen() instanceof InventoryScreen) mc.gui.setScreen(null);
        }
    }

    private void finish(Frame game, Frame inventory) {
        generation++;
        BiConsumer<Frame, Frame> cb = callback;
        callback = null;
        stage = Stage.IDLE;
        gameFrame = null;
        gameArrived = false;
        inventoryFrame = null;
        inventoryArrived = false;
        inventoryOpenedByUs = false;
        if (cb != null) cb.accept(game, inventory);
    }
}
