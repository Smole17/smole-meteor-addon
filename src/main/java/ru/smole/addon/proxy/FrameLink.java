package ru.smole.addon.proxy;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * One socket driven by two virtual threads: a reader that hands whole frames to the
 * controller, and a writer that drains a queue. Nothing else in the package blocks on IO.
 */
public final class FrameLink implements FrameSink {

    /** Never a legal frame — a packet always carries at least its id varint. */
    private static final byte[] POISON = new byte[0];

    private final Socket socket;
    private final BlockingQueue<byte[]> outbound = new LinkedBlockingQueue<>();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Object sendLock = new Object();

    private FrameLink(Socket socket) {
        this.socket = socket;
    }

    public static FrameLink start(Socket socket, InputStream in, String name, Consumer<byte[]> onFrame,
        Runnable onClosed) {
        FrameLink link = new FrameLink(socket);

        Thread.ofVirtual().name(name + "-read").start(() -> {
            try {
                while (!link.closed.get()) onFrame.accept(FrameCodec.readFrame(in));
            } catch (IOException | RuntimeException e) {
                // the peer hung up, or handed us something unreadable
            } finally {
                link.close();
                onClosed.run();
            }
        });

        Thread.ofVirtual().name(name + "-write").start(() -> {
            try (OutputStream out = new BufferedOutputStream(socket.getOutputStream())) {
                while (true) {
                    byte[] body = link.outbound.take();
                    if (body == POISON) return;
                    FrameCodec.writeFrame(out, body);
                }
            } catch (IOException e) {
                link.close();
            } catch (RuntimeException e) {
                // an unchecked exception out of writeFrame would kill the writer while send() keeps queueing
                link.close();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        return link;
    }

    @Override
    public void send(byte[] frameBody) {
        synchronized (sendLock) {
            if (!closed.get()) outbound.add(frameBody);
        }
    }

    @Override
    public void close() {
        synchronized (sendLock) {
            if (!closed.compareAndSet(false, true)) return;
            outbound.add(POISON);
        }

        try {
            socket.close();
        } catch (IOException ignored) {
            // closing a socket that is already gone is not news
        }
    }
}
