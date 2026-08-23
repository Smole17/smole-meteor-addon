package ru.smole.addon.proxy.detached;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import ru.smole.addon.proxy.ClientId;
import ru.smole.addon.proxy.ProxyState;
import ru.smole.addon.proxy.SessionListener;

class ControlClientTest {

    private static final class Fake implements ControlServer.Target {
        volatile boolean swapped;

        @Override
        public ProxyState state() {
            return ProxyState.listening("hothawk.net").withClient(ClientId.SECONDARY, true);
        }

        @Override
        public void swap() {
            swapped = true;
        }

        @Override
        public boolean stop() {
            return false;
        }

        @Override
        public void quit() {
        }
    }

    @Test
    void status_and_commands_travel_over_the_channel() throws Exception {
        Fake target = new Fake();
        try (ControlServer server = ControlServer.start("t0ken", target);
             ControlClient client = ControlClient.connect(
                 server.port(), "t0ken", SessionListener.NONE, () -> { })) {

            assertEquals(target.state(), client.status());
            client.swap();
            assertTrue(target.swapped);
            assertEquals(false, client.stop(), "a target with no session answered otherwise");
        }
    }

    @Test
    void events_are_handed_to_the_listener() throws Exception {
        CountDownLatch control = new CountDownLatch(1);
        AtomicReference<String> ended = new AtomicReference<>();
        SessionListener listener = new SessionListener() {
            @Override
            public void onControlChanged(ClientId active) {
                if (active == ClientId.SECONDARY) control.countDown();
            }

            @Override
            public void onSessionEnded(String reason) {
                ended.set(reason);
            }
        };

        try (ControlServer server = ControlServer.start("t0ken", new Fake());
             ControlClient client = ControlClient.connect(server.port(), "t0ken", listener, () -> { })) {

            server.broadcast(new ControlProtocol.Event(
                ControlProtocol.Event.Kind.CONTROL, ClientId.SECONDARY, ""));
            server.broadcast(new ControlProtocol.Event(
                ControlProtocol.Event.Kind.ENDED, ClientId.PRIMARY, "stopped"));

            assertTrue(control.await(5, TimeUnit.SECONDS), "the control event never arrived");
            for (int i = 0; i < 50 && ended.get() == null; i++) Thread.sleep(20);
            assertEquals("stopped", ended.get());
        }
    }

    @Test
    @Timeout(30)
    void racing_status_calls_and_broadcasts_never_cross_streams() throws Exception {
        Fake target = new Fake();
        int rounds = 200;
        AtomicInteger eventsSeen = new AtomicInteger();
        SessionListener listener = new SessionListener() {
            @Override
            public void onClientJoined(ClientId client) {
                eventsSeen.incrementAndGet();
            }
        };

        try (ControlServer server = ControlServer.start("t0ken", target);
             ControlClient client = ControlClient.connect(server.port(), "t0ken", listener, () -> { })) {

            Thread broadcaster = Thread.ofVirtual().start(() -> {
                for (int i = 0; i < rounds; i++) {
                    server.broadcast(new ControlProtocol.Event(
                        ControlProtocol.Event.Kind.JOINED, ClientId.PRIMARY, ""));
                }
            });

            for (int i = 0; i < rounds; i++) {
                assertEquals(target.state(), client.status(), "a status answer must never be an event line");
            }

            broadcaster.join(5_000);
            assertFalse(broadcaster.isAlive(), "the broadcaster thread never finished");

            for (int i = 0; i < 250 && eventsSeen.get() < rounds; i++) Thread.sleep(20);
            assertEquals(rounds, eventsSeen.get(),
                "not every broadcast event reached the listener while commands were in flight");
        }
    }

    /**
     * A stale session.properties can name an ephemeral port some unrelated program now holds:
     * it accepts and then says nothing. This runs on the render thread when the module is
     * enabled, so a greeting that never comes has to end in an error rather than a frozen game.
     */
    @Test
    void a_peer_that_accepts_and_stays_silent_fails_rather_than_hanging() throws Exception {
        try (ServerSocket silent = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            assertTimeoutPreemptively(Duration.ofSeconds(30),
                () -> assertThrows(IOException.class, () -> ControlClient.connect(
                    silent.getLocalPort(), "t0ken", SessionListener.NONE, () -> { })),
                "connect never came back from a greeting nobody sent");
        }
    }

    /** A child that dies leaves the module holding the socket its reader thread was on. */
    @Test
    void a_channel_that_ends_takes_its_socket_with_it() throws Exception {
        try (ServerSocket peer = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            AtomicReference<Socket> accepted = new AtomicReference<>();
            CountDownLatch greeted = new CountDownLatch(1);
            Thread.ofVirtual().start(() -> {
                try {
                    Socket socket = peer.accept();
                    accepted.set(socket);
                    new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
                        .readLine();
                    new PrintWriter(socket.getOutputStream(), true, StandardCharsets.UTF_8).println("ok");
                    greeted.countDown();
                } catch (IOException ignored) {
                    // the assertions below are what report a peer that never got there
                }
            });

            ControlClient client = ControlClient.connect(
                peer.getLocalPort(), "t0ken", SessionListener.NONE, () -> { });
            assertTrue(greeted.await(5, TimeUnit.SECONDS), "the fake child never greeted");

            Socket child = accepted.get();
            child.shutdownOutput();
            child.setSoTimeout(10_000);

            assertEquals(-1, child.getInputStream().read(),
                "the reader thread ended without closing the socket it owned");
            client.close();
        }
    }

    @Test
    void losing_the_channel_is_reported_once() throws Exception {
        CountDownLatch lost = new CountDownLatch(1);
        ControlServer server = ControlServer.start("t0ken", new Fake());
        ControlClient client = ControlClient.connect(server.port(), "t0ken", SessionListener.NONE, lost::countDown);

        server.close();

        assertTrue(lost.await(5, TimeUnit.SECONDS), "the module was never told the proxy went away");
        client.close();
    }
}
