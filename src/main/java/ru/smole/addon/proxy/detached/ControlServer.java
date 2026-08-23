package ru.smole.addon.proxy.detached;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.proxy.ProxyState;

/**
 * The detached proxy's remote control. It binds the loopback on an ephemeral port and answers
 * only to callers that open with the token from {@code session.properties} — the proxy relays
 * somebody's account, and "anyone on this machine may take control of it" is not a default
 * worth having.
 */
final class ControlServer implements Closeable {

    /** What the channel is allowed to do to the running proxy. */
    interface Target {
        ProxyState state();

        void swap();

        boolean stop();

        void quit();
    }

    /**
     * How long a fresh connection gets to prove itself. Only the handshake is bounded: an
     * adopted control client is legitimately silent for hours between commands, so a timeout
     * on the command loop below would hang up on the module rather than on a stray connection.
     */
    private static final int HANDSHAKE_TIMEOUT_MS = 5_000;

    private final ServerSocket socket;
    private final String token;
    private final Target target;
    private final List<PrintWriter> subscribers = new CopyOnWriteArrayList<>();
    private final List<Socket> connections = new CopyOnWriteArrayList<>();
    private volatile boolean closed;

    private ControlServer(ServerSocket socket, String token, Target target) {
        this.socket = socket;
        this.token = token;
        this.target = target;
    }

    static ControlServer start(String token, Target target) throws IOException {
        ServerSocket socket = new ServerSocket();
        socket.setReuseAddress(true);
        socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));

        ControlServer server = new ControlServer(socket, token, target);
        Thread.ofVirtual().name("dualclient-control-accept").start(server::acceptLoop);
        return server;
    }

    int port() {
        return socket.getLocalPort();
    }

    void broadcast(ControlProtocol.Event event) {
        String line = ControlProtocol.formatEvent(event);
        for (PrintWriter subscriber : subscribers) subscriber.println(line);
    }

    private void acceptLoop() {
        while (!closed) {
            try {
                Socket client = socket.accept();
                Thread.ofVirtual().name("dualclient-control").start(() -> serve(client));
            } catch (IOException e) {
                if (!closed) SmoleAddon.LOG.warn("DualClient: the control channel stopped accepting", e);
                return;
            }
        }
    }

    private void serve(Socket client) {
        connections.add(client);
        PrintWriter out = null;
        try (client;
             BufferedReader in = new BufferedReader(
                 new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8))) {

            out = new PrintWriter(client.getOutputStream(), true, StandardCharsets.UTF_8);
            client.setSoTimeout(HANDSHAKE_TIMEOUT_MS);
            String hello = in.readLine();
            if (hello == null || !hello.equals("hello " + token)) {
                out.println(ControlProtocol.ERR + " unauthorized");
                return;
            }
            out.println(ControlProtocol.OK);
            client.setSoTimeout(0);
            subscribers.add(out);

            String line;
            while ((line = in.readLine()) != null) {
                Optional<ControlProtocol.Command> command = ControlProtocol.parseCommand(line);
                if (command.isEmpty()) {
                    out.println(ControlProtocol.ERR + " unknown command");
                    continue;
                }
                if (!run(command.get(), out)) return;
            }
        } catch (IOException e) {
            // a control client hanging up is ordinary; the proxy keeps relaying either way
        } finally {
            connections.remove(client);
            if (out != null) subscribers.remove(out);
        }
    }

    /** @return false when this connection is done, which only {@code quit} decides */
    private boolean run(ControlProtocol.Command command, PrintWriter out) {
        switch (command) {
            case STATUS -> out.println(ControlProtocol.formatStatus(target.state()));
            case SWAP -> {
                target.swap();
                out.println(ControlProtocol.OK);
            }
            case STOP -> out.println(target.stop() ? ControlProtocol.OK : ControlProtocol.ERR + " no session");
            case QUIT -> {
                out.println(ControlProtocol.OK);
                out.flush();
                target.quit();
                return false;
            }
        }
        return true;
    }

    @Override
    public void close() {
        closed = true;
        try {
            socket.close();
        } catch (IOException ignored) {
            // closing a socket that is already gone is not news
        }
        for (Socket connection : connections) {
            try {
                connection.close();
            } catch (IOException ignored) {
                // closing a socket that is already gone is not news
            }
        }
    }
}
