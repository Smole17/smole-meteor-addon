package ru.smole.addon.proxy.detached;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.proxy.ProxyState;
import ru.smole.addon.proxy.SessionListener;

/**
 * The module's end of the control channel. One reader thread owns the socket: it turns
 * {@code event …} lines into listener calls and hands anything else to whoever is waiting on
 * an answer, so a status poll from the HUD thread can never eat an event.
 */
final class ControlClient implements Closeable {

    private static final long ANSWER_TIMEOUT_MS = 5_000;

    /**
     * How long the reader will hold a non-event line open for {@link #ask} to claim before
     * giving up on it. A caller is always already parked in {@code answers.poll} before its
     * answer can arrive — {@code ask} sends the command and polls under the same lock before
     * releasing it — so this only has to absorb ordinary scheduling jitter, not a real wait.
     * Kept short (well under {@link #ANSWER_TIMEOUT_MS}) so one unclaimed line — a caller that
     * already gave up, or a protocol surprise — cannot stall the single reader thread, and
     * therefore event delivery, for seconds at a time.
     */
    private static final long HANDOFF_TIMEOUT_MS = 250;

    private final Socket socket;
    private final PrintWriter out;
    private final SynchronousQueue<String> answers = new SynchronousQueue<>();
    private final SessionListener listener;
    private final Runnable onLost;
    private final AtomicBoolean lost = new AtomicBoolean();
    private final Object commandLock = new Object();

    private ControlClient(Socket socket, PrintWriter out, SessionListener listener, Runnable onLost) {
        this.socket = socket;
        this.out = out;
        this.listener = listener;
        this.onLost = onLost;
    }

    static ControlClient connect(int port, String token, SessionListener listener, Runnable onLost)
        throws IOException {

        Socket socket = new Socket(InetAddress.getLoopbackAddress(), port);
        socket.setTcpNoDelay(true);
        // A stale session.properties can name a port some unrelated program now holds: it
        // accepts and then says nothing. This call comes from the module being enabled, which
        // is the render thread, so a greeting nobody sends must end in an error rather than a
        // frozen game.
        socket.setSoTimeout((int) ANSWER_TIMEOUT_MS);

        String greeting;
        PrintWriter out;
        BufferedReader in;
        try {
            out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);
            in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            out.println("hello " + token);
            greeting = in.readLine();
        } catch (IOException e) {
            socket.close();
            throw e;
        }
        if (!ControlProtocol.OK.equals(greeting)) {
            socket.close();
            throw new IOException("the detached proxy refused this token: " + greeting);
        }
        // Events arrive whenever the child has news, which can be hours apart; the reader
        // below has to be allowed to wait that long.
        socket.setSoTimeout(0);

        ControlClient client = new ControlClient(socket, out, listener, onLost);
        Thread.ofVirtual().name("dualclient-control-reader").start(() -> client.readLoop(in));
        return client;
    }

    private void readLoop(BufferedReader in) {
        try {
            String line;
            while ((line = in.readLine()) != null) {
                var event = ControlProtocol.parseEvent(line);
                if (event.isPresent()) {
                    dispatch(event.get());
                } else {
                    boolean claimed = answers.offer(line, HANDOFF_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    if (!claimed) {
                        SmoleAddon.LOG.warn(
                            "DualClient: the control channel answered a line nobody was waiting for: {}", line);
                    }
                }
            }
        } catch (IOException | InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            // The stream ending is how a dead child announces itself, and nothing else is
            // going to close the socket it left behind.
            close();
            if (lost.compareAndSet(false, true)) onLost.run();
        }
    }

    private void dispatch(ControlProtocol.Event event) {
        switch (event.kind()) {
            case JOINED -> listener.onClientJoined(event.client());
            case LEFT -> listener.onClientLeft(event.client());
            case CONTROL -> listener.onControlChanged(event.client());
            case ENDED -> listener.onSessionEnded(event.reason());
        }
    }

    ProxyState status() throws IOException {
        return ControlProtocol.parseStatus(ask(ControlProtocol.Command.STATUS))
            .orElseThrow(() -> new IOException("the detached proxy answered no snapshot"));
    }

    void swap() throws IOException {
        ask(ControlProtocol.Command.SWAP);
    }

    /** @return false when the proxy had no session to end */
    boolean stop() throws IOException {
        return ask(ControlProtocol.Command.STOP).startsWith(ControlProtocol.OK);
    }

    void quit() {
        try {
            ask(ControlProtocol.Command.QUIT);
        } catch (IOException e) {
            SmoleAddon.LOG.info("DualClient: the detached proxy was gone before it could be told to quit");
        }
    }

    private String ask(ControlProtocol.Command command) throws IOException {
        synchronized (commandLock) {
            out.println(command.name().toLowerCase(java.util.Locale.ROOT));
            try {
                String answer = answers.poll(ANSWER_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                if (answer == null) throw new IOException("the detached proxy did not answer " + command);
                return answer;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted waiting for " + command, e);
            }
        }
    }

    @Override
    public void close() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // the reader thread ends with the stream either way
        }
    }
}
