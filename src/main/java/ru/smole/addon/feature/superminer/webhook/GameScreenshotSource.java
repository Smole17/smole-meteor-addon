package ru.smole.addon.feature.superminer.webhook;

import java.util.function.BiConsumer;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.util.ScreenshotRecorder;
import ru.smole.addon.SmoleAddon;

/**
 * Captures the real framebuffer.
 *
 * <p>Two things make this awkward and both are handled here rather than leaking out:
 *
 * <p><b>Pixels must be copied on the render thread.</b> {@link NativeImage} wraps a
 * native buffer that is freed when the callback returns, so {@code makePixelArray()}
 * happens immediately and everything downstream works on a plain {@code int[]}.
 *
 * <p><b>The inventory is only rendered when its screen is open.</b> There is no
 * offscreen path to it short of reimplementing the screen, so the screen is opened for
 * one frame and closed. Closing sends the vanilla {@code CloseHandledScreenC2SPacket(0)}
 * — byte-identical to a player pressing E twice, so this is not a tell. It is skipped
 * whenever another screen is already open, so we never reach into a container the
 * operator opened.
 *
 * <p>A deadline exists because rendering can simply stop — a minimised window on macOS
 * produces no frames at all. When it expires the callback fires with nulls and the
 * message goes out as text.
 */
public final class GameScreenshotSource implements ScreenshotSource {

    private enum Stage { IDLE, WANT_GAME, WANT_INVENTORY }

    private final MinecraftClient mc;
    private final long deadlineMs;

    private Stage stage = Stage.IDLE;
    private boolean wantInventory;
    private BiConsumer<Frame, Frame> callback;
    private Frame gameFrame;
    private long startedMs;
    private boolean inventoryOpenedByUs;

    public GameScreenshotSource(MinecraftClient mc, long deadlineMs) {
        this.mc = mc;
        this.deadlineMs = deadlineMs;
    }

    @Override
    public void request(boolean withInventory, BiConsumer<Frame, Frame> callback) {
        if (stage != Stage.IDLE) {
            // One capture at a time; the notifier serialises, so this is a bug guard.
            callback.accept(null, null);
            return;
        }
        this.callback = callback;
        this.wantInventory = withInventory;
        this.gameFrame = null;
        this.stage = Stage.WANT_GAME;
        this.startedMs = Long.MIN_VALUE;
        this.inventoryOpenedByUs = false;
    }

    @Override
    public void tick(long nowMs) {
        if (stage == Stage.IDLE) return;
        if (startedMs == Long.MIN_VALUE) startedMs = nowMs;
        if (nowMs - startedMs >= deadlineMs) {
            // Out of time. Send whatever we have — never nothing.
            finish(gameFrame, null);
        }
    }

    /** Call from the render pass, after the world has been drawn. */
    public void onRender() {
        if (stage == Stage.IDLE) return;
        try {
            switch (stage) {
                case WANT_GAME -> {
                    gameFrame = grab();
                    if (!wantInventory) {
                        finish(gameFrame, null);
                        return;
                    }
                    if (mc.currentScreen != null) {
                        // Someone else's GUI is open; take the game frame and stop.
                        finish(gameFrame, null);
                        return;
                    }
                    if (mc.player != null) {
                        mc.setScreen(new InventoryScreen(mc.player));
                        inventoryOpenedByUs = true;
                        stage = Stage.WANT_INVENTORY;
                    } else {
                        finish(gameFrame, null);
                    }
                }
                case WANT_INVENTORY -> {
                    Frame inv = grab();
                    closeInventory();
                    finish(gameFrame, inv);
                }
                default -> { }
            }
        } catch (Throwable t) {
            SmoleAddon.LOG.debug("SuperMiner webhook: screenshot capture failed", t);
            closeInventory();
            finish(gameFrame, null);
        }
    }

    private Frame grab() {
        Frame[] out = new Frame[1];
        ScreenshotRecorder.takeScreenshot(mc.getFramebuffer(), image -> {
            // Copy now: the native buffer behind this image dies with the callback.
            out[0] = new Frame(image.makePixelArray(), image.getWidth(), image.getHeight());
        });
        return out[0];
    }

    private void closeInventory() {
        if (inventoryOpenedByUs) {
            inventoryOpenedByUs = false;
            if (mc.currentScreen instanceof InventoryScreen) mc.setScreen(null);
        }
    }

    private void finish(Frame game, Frame inventory) {
        BiConsumer<Frame, Frame> cb = callback;
        callback = null;
        gameFrame = null;
        stage = Stage.IDLE;
        inventoryOpenedByUs = false;
        if (cb != null) cb.accept(game, inventory);
    }
}
