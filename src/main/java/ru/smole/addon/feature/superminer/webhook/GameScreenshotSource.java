package ru.smole.addon.feature.superminer.webhook;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BiConsumer;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.InventoryScreen;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.util.ScreenshotRecorder;
import ru.smole.addon.SmoleAddon;

/**
 * Captures the real framebuffer, driven entirely from the client tick.
 *
 * <p><b>Why tick-driven, not render-driven.</b> {@link ScreenshotRecorder#takeScreenshot}
 * does not capture synchronously: it schedules a GPU copy and hands its consumer off to
 * run once the GPU fence signals — some frames later, on the same client thread, not
 * inline with the call. An earlier version of this class called it from a
 * {@code Render3DEvent} render hook and read the result immediately afterwards; the
 * result was always null, because the local variable meant to hold it was read before
 * the deferred callback had ever run. Driving the capture from the render hook was
 * wrong for a second reason too: {@code Render3DEvent} fires during world rendering,
 * before the HUD and before any open screen are composited, so a capture taken there
 * would show neither. Vanilla's own F2 screenshot has the shape this class now copies:
 * it is triggered from the keyboard handler, not a render hook, and works because
 * {@link MinecraftClient#getFramebuffer()} always holds the last fully composited
 * frame, however it got there. So there is no render hook here at all — the previous
 * {@code onRender()} entry point is gone — and instead a small state machine advances
 * one step per {@link #tick}, taking as many ticks as the async capture and the
 * inventory settle time require.
 *
 * <p><b>Pixels are copied inside the capture callback.</b> {@link NativeImage} wraps a
 * native buffer that is freed when the callback returns, so {@code copyPixelsArgb()}
 * happens immediately and everything downstream works on a plain {@code int[]}.
 * {@code copyPixelsArgb()} is used rather than the deprecated, RGBA-only
 * {@code makePixelArray()}; it returns the same ARGB layout {@link JpegEncoder#encode}
 * expects.
 *
 * <p><b>The inventory is only rendered when its screen is open.</b> There is no
 * offscreen path to it short of reimplementing the screen, so the screen is opened,
 * given a couple of ticks to actually draw and land in the framebuffer, captured, then
 * closed. Closing sends the vanilla {@code CloseHandledScreenC2SPacket(0)} —
 * byte-identical to a player pressing E twice, so this is not a tell. It is skipped
 * whenever another screen is already open, so we never reach into a container the
 * operator opened.
 *
 * <p><b>Requests cross threads through a bounded queue.</b> {@link #request} can be
 * called off the client thread — the notifier may be reacting to a netty-thread event
 * such as a disconnect — so it does nothing but hand the request to a queue and
 * return, the same pattern {@code SuperMinerFailsafe.onPacket} uses in this codebase
 * for the same reason. Everything else — {@link #tick}, the capture callbacks, the
 * frame fields — runs only on the client thread: the fenced capture callback fires
 * from inside the main render loop, not from a separate GPU thread, so none of those
 * fields need synchronisation of their own. Only the request queue crosses threads.
 *
 * <p>A deadline still applies across the whole sequence, because rendering can simply
 * stop — a minimised window on macOS produces no frames at all. When it expires the
 * callback fires with whatever was captured so far, possibly nothing, and the message
 * goes out degraded rather than not at all.
 */
public final class GameScreenshotSource implements ScreenshotSource {

    private enum Stage {
        IDLE, GAME_REQUESTED, GAME_PENDING, INVENTORY_WAIT, INVENTORY_REQUESTED, INVENTORY_PENDING
    }

    /** How many client ticks the inventory screen gets to actually draw before it is
     *  captured — long enough that it has landed in the framebuffer vanilla's own
     *  screenshot code reads from. */
    private static final long INVENTORY_SETTLE_TICKS = 2;
    /** Bounds the request queue so a stuck capture cannot grow it without bound while
     *  no tick is draining it fast enough. */
    private static final int MAX_QUEUED = 4;

    private record QueuedRequest(boolean withInventory, BiConsumer<Frame, Frame> callback) {}

    private final MinecraftClient mc;
    private final long deadlineMs;

    /** Crosses threads: {@link #request} may run on netty. Everything below this
     *  field is touched only from {@link #tick}, on the client thread. */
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
    /** Bumped whenever a request starts ({@link #pollQueue}) or ends ({@link #finish}).
     *  A capture lambda captures the value at issue time and, on firing, must compare
     *  it against the live value before touching the frame fields — see the capture
     *  methods below for why. */
    private long generation;

    public GameScreenshotSource(MinecraftClient mc, long deadlineMs) {
        this.mc = mc;
        this.deadlineMs = deadlineMs;
    }

    /** Enqueue only — except for the one path below that must still complete a
     *  callback rather than merely drop it. Safe to call from any thread. */
    @Override
    public void request(boolean withInventory, BiConsumer<Frame, Frame> callback) {
        if (queue.size() >= MAX_QUEUED) {
            // Unlike SuperMinerFailsafe's packet queue, this queue holds callbacks,
            // not just data: a dropped packet loses only data, but a dropped callback
            // strands a promise — the evicted caller would never learn its capture
            // finished, so its notification would queue forever and never release
            // its slot. Completing it with (null, null) here keeps the "invoked
            // exactly once on every path" contract and sends that caller's message
            // text-only, which is the intended degradation. Do not simplify this
            // back to a bare poll().
            QueuedRequest evicted = queue.poll();
            if (evicted != null) evicted.callback().accept(null, null);
        }
        queue.add(new QueuedRequest(withInventory, callback));
    }

    /** Client thread only. Advances the state machine by one step. */
    @Override
    public void tick(long nowMs) {
        tickCounter++;

        if (stage != Stage.IDLE && nowMs - startedMs >= deadlineMs) {
            // Out of time somewhere in the sequence. Send whatever we captured so
            // far — never nothing.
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
            SmoleAddon.LOG.debug("SuperMiner webhook: screenshot capture failed", t);
            closeInventory();
            finish(gameFrame, null);
        }
    }

    private void pollQueue(long nowMs) {
        QueuedRequest req = queue.poll();
        if (req == null) return;
        generation++; // a new request owns the frame fields from here on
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
        ScreenshotRecorder.takeScreenshot(mc.getFramebuffer(), image -> {
            // Runs later, once the GPU fence signals, but still on the client
            // thread — possibly many ticks later, e.g. while the window is
            // minimised and no frame ever renders to drain the fenced task. By
            // the time it fires, the deadline may already have finished this
            // request and a new one may already own the frame fields. A late
            // callback from an abandoned capture must be DROPPED, not applied,
            // or it silently clobbers (or satisfies) a request that isn't its
            // own — hence the generation check before touching anything.
            if (gen != generation) return;
            try {
                gameFrame = new Frame(image.copyPixelsArgb(), image.getWidth(), image.getHeight());
            } catch (Throwable t) {
                SmoleAddon.LOG.debug("SuperMiner webhook: game frame copy failed", t);
            } finally {
                gameArrived = true;
            }
        });
        stage = Stage.GAME_PENDING;
    }

    private void afterGame() {
        if (!gameArrived) return; // still waiting on the fenced GPU callback
        if (!wantInventory || mc.currentScreen != null || mc.player == null) {
            // No inventory wanted, someone else's GUI is already open (never reach
            // into a container the operator opened), or there is no player to open
            // one for.
            finish(gameFrame, null);
            return;
        }
        mc.setScreen(new InventoryScreen(mc.player));
        inventoryOpenedByUs = true;
        inventoryOpenedAtTick = tickCounter;
        stage = Stage.INVENTORY_WAIT;
    }

    private void afterInventoryWait() {
        if (tickCounter - inventoryOpenedAtTick < INVENTORY_SETTLE_TICKS) return;
        stage = Stage.INVENTORY_REQUESTED;
    }

    private void requestInventory() {
        // Recheck rather than trust the state from afterGame(): the operator has had
        // the whole settle window to close or replace the screen we opened, and this
        // image leaves the machine, so an unintended screen must never be captured.
        if (!inventoryOpenedByUs || !(mc.currentScreen instanceof InventoryScreen)) {
            closeInventory();
            finish(gameFrame, null);
            return;
        }
        long gen = generation;
        ScreenshotRecorder.takeScreenshot(mc.getFramebuffer(), image -> {
            // See requestGame() for why a generation mismatch must be dropped, not
            // applied.
            if (gen != generation) return;
            try {
                inventoryFrame = new Frame(image.copyPixelsArgb(), image.getWidth(), image.getHeight());
            } catch (Throwable t) {
                SmoleAddon.LOG.debug("SuperMiner webhook: inventory frame copy failed", t);
            } finally {
                inventoryArrived = true;
            }
        });
        stage = Stage.INVENTORY_PENDING;
    }

    private void afterInventory() {
        if (!inventoryArrived) return;
        closeInventory();
        finish(gameFrame, inventoryFrame);
    }

    private void closeInventory() {
        if (inventoryOpenedByUs) {
            inventoryOpenedByUs = false;
            if (mc.currentScreen instanceof InventoryScreen) mc.setScreen(null);
        }
    }

    private void finish(Frame game, Frame inventory) {
        generation++; // disown the frame fields: any capture still in flight is now stale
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
