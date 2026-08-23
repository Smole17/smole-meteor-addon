package ru.smole.addon.proxy.detached;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import ru.smole.addon.proxy.ClientId;
import ru.smole.addon.proxy.ProxyState;

class ControlServerTest {

    private static class Fake implements ControlServer.Target {
        final AtomicBoolean swapped = new AtomicBoolean();
        final AtomicBoolean quit = new AtomicBoolean();
        boolean stopResult = true;

        @Override
        public ProxyState state() {
            return ProxyState.listening("hothawk.net").withClient(ClientId.PRIMARY, true);
        }

        @Override
        public void swap() {
            swapped.set(true);
        }

        @Override
        public boolean stop() {
            return stopResult;
        }

        @Override
        public void quit() {
            quit.set(true);
        }
    }

    private record Wire(Socket socket, BufferedReader in, PrintWriter out) implements AutoCloseable {
        @Override
        public void close() throws Exception {
            socket.close();
        }
    }

    private static Wire dial(int port, String token) throws Exception {
        Socket socket = new Socket(InetAddress.getLoopbackAddress(), port);
        socket.setSoTimeout(5_000);
        BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        PrintWriter out = new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8);
        out.println("hello " + token);
        return new Wire(socket, in, out);
    }

    @Test
    void the_wrong_token_gets_nothing() throws Exception {
        Fake target = new Fake();
        try (ControlServer server = ControlServer.start("right", target);
             Wire wire = dial(server.port(), "wrong")) {

            assertEquals("err unauthorized", wire.in().readLine());
            assertNull(wire.in().readLine(), "the socket was left open to an unauthorised caller");
        }
    }

    @Test
    void status_answers_the_targets_snapshot_and_commands_reach_it() throws Exception {
        Fake target = new Fake();
        try (ControlServer server = ControlServer.start("t0ken", target);
             Wire wire = dial(server.port(), "t0ken")) {

            assertEquals("ok", wire.in().readLine());

            wire.out().println("status");
            assertEquals(target.state(), ControlProtocol.parseStatus(wire.in().readLine()).orElseThrow());

            wire.out().println("swap");
            assertEquals("ok", wire.in().readLine());
            assertTrue(target.swapped.get());

            wire.out().println("nonsense");
            assertEquals("err unknown command", wire.in().readLine());
        }
    }

    @Test
    void events_reach_every_connected_control_client() throws Exception {
        Fake target = new Fake();
        try (ControlServer server = ControlServer.start("t0ken", target);
             Wire first = dial(server.port(), "t0ken");
             Wire second = dial(server.port(), "t0ken")) {

            assertEquals("ok", first.in().readLine());
            assertEquals("ok", second.in().readLine());

            server.broadcast(new ControlProtocol.Event(
                ControlProtocol.Event.Kind.ENDED, ClientId.PRIMARY, "both clients disconnected"));

            assertEquals("event ended both clients disconnected", first.in().readLine());
            assertEquals("event ended both clients disconnected", second.in().readLine());
        }
    }

    @Test
    void stop_answers_ok_when_the_session_stopped() throws Exception {
        Fake target = new Fake();
        target.stopResult = true;
        try (ControlServer server = ControlServer.start("t0ken", target);
             Wire wire = dial(server.port(), "t0ken")) {

            assertEquals("ok", wire.in().readLine());
            wire.out().println("stop");
            assertEquals("ok", wire.in().readLine());
        }
    }

    @Test
    void stop_answers_error_when_no_session_exists() throws Exception {
        Fake target = new Fake();
        target.stopResult = false;
        try (ControlServer server = ControlServer.start("t0ken", target);
             Wire wire = dial(server.port(), "t0ken")) {

            assertEquals("ok", wire.in().readLine());
            wire.out().println("stop");
            assertEquals("err no session", wire.in().readLine());
        }
    }

    /**
     * A loopback connection that opens and then says nothing would otherwise park a virtual
     * thread and a file descriptor for as long as the proxy runs.
     */
    @Test
    void a_connection_that_never_says_hello_is_hung_up_on() throws Exception {
        try (ControlServer server = ControlServer.start("t0ken", new Fake());
             Socket silent = new Socket(InetAddress.getLoopbackAddress(), server.port())) {

            silent.setSoTimeout(30_000);

            assertEquals(-1, silent.getInputStream().read(),
                "the server was still waiting for a handshake nobody was going to send");
        }
    }

    /** The same timeout must not reach the command loop: a control client is silent for hours. */
    @Test
    void a_client_that_has_said_hello_is_left_alone_between_commands() throws Exception {
        Fake target = new Fake();
        try (ControlServer server = ControlServer.start("t0ken", target);
             Wire wire = dial(server.port(), "t0ken")) {

            assertEquals("ok", wire.in().readLine());
            Thread.sleep(6_000);

            wire.out().println("status");
            assertEquals(target.state(), ControlProtocol.parseStatus(wire.in().readLine()).orElseThrow());
        }
    }

    @Test
    void quit_answers_before_it_takes_the_server_down() throws Exception {
        Fake target = new Fake() {
            @Override
            public void quit() {
                super.quit();
                throw new RuntimeException("simulated quit side-effect");
            }
        };
        try (ControlServer server = ControlServer.start("t0ken", target);
             Wire wire = dial(server.port(), "t0ken")) {

            assertEquals("ok", wire.in().readLine());
            wire.out().println("quit");

            assertEquals("ok", wire.in().readLine());
            assertTrue(target.quit.get());
        }
    }
}
