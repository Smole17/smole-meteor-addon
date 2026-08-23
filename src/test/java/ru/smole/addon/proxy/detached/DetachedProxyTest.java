package ru.smole.addon.proxy.detached;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.logging.log4j.core.config.ConfigurationSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.smole.addon.proxy.ClientId;
import ru.smole.addon.proxy.ProxyServer;
import ru.smole.addon.proxy.ProxyState;
import ru.smole.addon.proxy.SessionListener;

class DetachedProxyTest {

    private static final class Fake implements ControlServer.Target {
        volatile boolean swapped;
        volatile String nickname = "";
        volatile long startedAt;
        final AtomicInteger statusCalls = new AtomicInteger();

        @Override
        public ProxyState state() {
            statusCalls.incrementAndGet();
            return ProxyState.listening("hothawk.net")
                .withClient(ClientId.PRIMARY, true)
                .withSession(nickname, startedAt);
        }

        @Override
        public void swap() {
            swapped = true;
        }

        @Override
        public boolean stop() {
            return true;
        }

        @Override
        public void quit() {
        }
    }

    @Test
    void a_live_child_is_adopted_and_driven(@TempDir Path dir) throws Exception {
        Fake target = new Fake();
        try (ControlServer server = ControlServer.start("t0ken", target)) {
            SessionFile.write(dir, new SessionFile.Handle(1L, server.port(), "t0ken",
                "0.0.0.0", 25566, "hothawk.net", System.currentTimeMillis()));

            try (DetachedProxy proxy = DetachedProxy.adopt(dir, SessionListener.NONE, () -> { })) {
                assertEquals("hothawk.net", proxy.state().serverAddress());
                assertTrue(proxy.state().primaryOnline());

                proxy.swap();
                assertTrue(target.swapped);
            }
        }
    }

    @Test
    void a_stale_file_is_not_adopted_and_is_cleared(@TempDir Path dir) throws Exception {
        int deadPort;
        try (java.net.ServerSocket probe =
            new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            deadPort = probe.getLocalPort();
        }
        SessionFile.write(dir, new SessionFile.Handle(1L, deadPort, "t0ken",
            "0.0.0.0", 25566, "hothawk.net", System.currentTimeMillis()));

        assertThrows(IOException.class, () -> DetachedProxy.adopt(dir, SessionListener.NONE, () -> { }));
        assertTrue(SessionFile.read(dir).isEmpty(), "the stale file was left behind");
    }

    /**
     * The HUD calls {@link DetachedProxy#state()} every frame; if it asked the channel for a
     * fresh snapshot each time, a wedged child would stall the render thread. So this checks
     * both halves of that guarantee: reading the snapshot never costs a round trip, and an
     * event broadcast afterward still reaches it.
     */
    @Test
    void state_is_cached_and_updated_by_events_rather_than_asked_for_again(@TempDir Path dir) throws Exception {
        Fake target = new Fake();
        try (ControlServer server = ControlServer.start("t0ken", target)) {
            SessionFile.write(dir, new SessionFile.Handle(1L, server.port(), "t0ken",
                "0.0.0.0", 25566, "hothawk.net", System.currentTimeMillis()));

            try (DetachedProxy proxy = DetachedProxy.adopt(dir, SessionListener.NONE, () -> { })) {
                assertTrue(proxy.state().primaryOnline());
                assertFalse(proxy.state().secondaryOnline());
                assertEquals(1, target.statusCalls.get(), "adopt should read one snapshot, not poll for it");

                server.broadcast(new ControlProtocol.Event(ControlProtocol.Event.Kind.JOINED, ClientId.SECONDARY, ""));

                boolean secondaryJoined = false;
                for (int i = 0; i < 100 && !secondaryJoined; i++) {
                    secondaryJoined = proxy.state().secondaryOnline();
                    if (!secondaryJoined) Thread.sleep(20);
                }
                assertTrue(secondaryJoined, "the secondary's join never reached the cached snapshot");

                // A join asks for one more snapshot, off this thread, because nothing else
                // carries the nickname and the uptime; let that land before counting.
                for (int i = 0; i < 100 && target.statusCalls.get() < 2; i++) Thread.sleep(20);
                int settled = target.statusCalls.get();
                for (int i = 0; i < 100; i++) proxy.state();
                assertEquals(settled, target.statusCalls.get(),
                    "state() must never ask the child for a fresh snapshot");
            }
        }
    }

    /**
     * The in-process path resets its snapshot in {@code ProxyServer.runSession}'s finally,
     * which is not a listener call and so never crosses the channel. A stop, or the server
     * restarting under a session, closes the sinks without either client being seen to leave —
     * so the ending itself is the only thing that can tell this side the session is over.
     */
    @Test
    void a_session_that_ends_puts_the_snapshot_back_to_listening(@TempDir Path dir) throws Exception {
        Fake target = new Fake();
        try (ControlServer server = ControlServer.start("t0ken", target)) {
            SessionFile.write(dir, new SessionFile.Handle(1L, server.port(), "t0ken",
                "0.0.0.0", 25566, "hothawk.net", System.currentTimeMillis()));

            try (DetachedProxy proxy = DetachedProxy.adopt(dir, SessionListener.NONE, () -> { })) {
                server.broadcast(new ControlProtocol.Event(
                    ControlProtocol.Event.Kind.JOINED, ClientId.SECONDARY, ""));
                for (int i = 0; i < 250 && !proxy.state().secondaryOnline(); i++) Thread.sleep(20);
                assertTrue(proxy.state().sessionRunning(), "the join never reached the cached snapshot");

                server.broadcast(new ControlProtocol.Event(
                    ControlProtocol.Event.Kind.ENDED, ClientId.PRIMARY, "the server went away"));

                for (int i = 0; i < 250 && proxy.state().sessionRunning(); i++) Thread.sleep(20);
                assertFalse(proxy.state().primaryOnline(), "the HUD would still name a primary that is gone");
                assertFalse(proxy.state().secondaryOnline(), "the HUD would still name a secondary that is gone");
                assertTrue(proxy.state().listening(), "the proxy is still bound, the session is not");
                assertEquals("hothawk.net", proxy.state().serverAddress());
            }
        }
    }

    /**
     * The nickname and the moment a session began ride on a status answer and on nothing else,
     * and the module asks for one only when it attaches — so without a refresh every session
     * that starts later shows an empty name and an uptime stuck at zero.
     */
    @Test
    void a_session_that_starts_after_attaching_still_gets_its_nickname(@TempDir Path dir) throws Exception {
        Fake target = new Fake();
        try (ControlServer server = ControlServer.start("t0ken", target)) {
            SessionFile.write(dir, new SessionFile.Handle(1L, server.port(), "t0ken",
                "0.0.0.0", 25566, "hothawk.net", System.currentTimeMillis()));

            try (DetachedProxy proxy = DetachedProxy.adopt(dir, SessionListener.NONE, () -> { })) {
                assertEquals("", proxy.state().nickname(), "there was no session to name yet");

                target.nickname = "Smole";
                target.startedAt = 1724457600000L;
                server.broadcast(new ControlProtocol.Event(
                    ControlProtocol.Event.Kind.JOINED, ClientId.PRIMARY, ""));

                for (int i = 0; i < 250 && proxy.state().nickname().isEmpty(); i++) Thread.sleep(20);
                assertEquals("Smole", proxy.state().nickname());
                assertEquals(1724457600000L, proxy.state().startedAtMillis(), "the uptime row would read 0:00");
            }
        }
    }

    /**
     * The child adopted here was launched with whatever bind setting was in force then, which
     * need not be the one this game holds now: a notice that names only the upstream address
     * sends the pair to a port nothing is listening on.
     */
    @Test
    void an_adopted_child_reports_the_address_it_actually_listens_on(@TempDir Path dir) throws Exception {
        try (ControlServer server = ControlServer.start("t0ken", new Fake())) {
            SessionFile.write(dir, new SessionFile.Handle(1L, server.port(), "t0ken",
                "127.0.0.1", 25599, "hothawk.net", System.currentTimeMillis()));

            try (DetachedProxy proxy = DetachedProxy.adopt(dir, SessionListener.NONE, () -> { })) {
                assertEquals("127.0.0.1", proxy.bindAddress());
                assertEquals(25599, proxy.bindPort());
            }
        }
    }

    /**
     * {@code adopt} fails for a child that is very much alive too — a token that stopped
     * matching, or one that will not answer — and the module falls through to {@code launch}
     * for all of them. Deleting the file there would leave that child holding the bind port
     * and the account's upstream link with nothing left naming it.
     */
    @Test
    void launching_refuses_while_the_recorded_child_still_answers(@TempDir Path dir) throws Exception {
        try (ControlServer server = ControlServer.start("t0ken", new Fake())) {
            SessionFile.write(dir, new SessionFile.Handle(1L, server.port(), "t0ken",
                "0.0.0.0", 25566, "hothawk.net", System.currentTimeMillis()));

            IOException refused = assertThrows(IOException.class, () -> DetachedProxy.launch(
                new ProxyServer.Settings("0.0.0.0", 25566, "hothawk.net"), 30, dir,
                SessionListener.NONE, () -> { }));

            assertTrue(refused.getMessage().contains("0.0.0.0:25566"), refused.getMessage());
            assertTrue(SessionFile.read(dir).isPresent(), "the running child was left unadoptable");
        }
    }

    /** The other half of that guard: nothing running means nothing worth keeping on disk. */
    @Test
    void a_session_file_no_port_answers_for_is_cleared(@TempDir Path dir) throws Exception {
        int deadPort;
        try (java.net.ServerSocket probe = new java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            deadPort = probe.getLocalPort();
        }
        SessionFile.write(dir, new SessionFile.Handle(1L, deadPort, "t0ken",
            "0.0.0.0", 25566, "hothawk.net", 1L));

        DetachedProxy.clearStaleSession(dir);
        assertTrue(SessionFile.read(dir).isEmpty(), "a file nothing answers for was kept");

        DetachedProxy.clearStaleSession(dir);
        assertTrue(SessionFile.read(dir).isEmpty(), "no file at all is not a failure");
    }

    /**
     * A child that died on an uncaught exception ends its log with the outermost frames, which
     * name the thread it died on rather than what killed it.
     */
    @Test
    void the_failure_reported_is_the_throwable_and_not_the_frames_under_it(@TempDir Path dir) throws Exception {
        Path log = dir.resolve("proxy.log");
        Files.writeString(log, String.join("\n",
            "[00:00:00] [main/INFO] [DetachedProxyMain]: starting",
            "Exception in thread \"main\" java.net.BindException: Address already in use",
            "\tat java.base/sun.nio.ch.Net.bind(Net.java:565)",
            "\tat ru.smole.addon.proxy.ProxyServer.start(ProxyServer.java:1)",
            "\tat ru.smole.addon.proxy.detached.DetachedProxyMain.main(DetachedProxyMain.java:1)"),
            StandardCharsets.UTF_8);

        assertTrue(DetachedProxy.cause(log).contains("BindException"), DetachedProxy.cause(log));

        Files.writeString(log, "\n[00:00:00] [main/INFO] [DetachedProxyMain]: it just never bound\n",
            StandardCharsets.UTF_8);
        assertTrue(DetachedProxy.cause(log).contains("it just never bound"), DetachedProxy.cause(log));
    }

    /**
     * Launched with {@code -cp} alone, log4j2 keeps nothing below ERROR and proxy.log is empty
     * for a healthy child — which is exactly the child whose log the module has to read to say
     * what went wrong.
     */
    @Test
    void the_child_is_pointed_at_a_logging_configuration_it_can_find(@TempDir Path dir) throws Exception {
        List<String> command = DetachedProxy.command(
            new ProxyServer.Settings("0.0.0.0", 25566, "hothawk.net"), 30, dir, "addon.jar");

        String property = command.stream().filter(argument -> argument.startsWith("-Dlog4j"))
            .findFirst().orElseThrow(() -> new AssertionError("the child was given no logging configuration"));
        assertTrue(command.indexOf(property) < command.indexOf("ru.smole.addon.proxy.detached.DetachedProxyMain"),
            "a -D after the main class is an argument to the child, not a setting for its JVM");

        String resource = property.substring(property.lastIndexOf(':') + 1);
        ConfigurationSource source = ConfigurationSource.fromResource(resource, null);
        assertNotNull(source, "log4j2 cannot find " + resource + " on the classpath the child is given");
        assertTrue(new String(source.getInputStream().readAllBytes(), StandardCharsets.UTF_8)
                .contains("level=\"INFO\""),
            "the child's own INFO lines would still be dropped");
    }

    @Test
    void quitting_does_not_report_the_proxy_as_lost(@TempDir Path dir) throws Exception {
        Fake target = new Fake();
        try (ControlServer server = ControlServer.start("t0ken", target)) {
            SessionFile.write(dir, new SessionFile.Handle(1L, server.port(), "t0ken",
                "0.0.0.0", 25566, "hothawk.net", System.currentTimeMillis()));

            CountDownLatch lost = new CountDownLatch(1);
            DetachedProxy proxy = DetachedProxy.adopt(dir, SessionListener.NONE, lost::countDown);

            proxy.quit();

            assertFalse(lost.await(1, TimeUnit.SECONDS), "a shutdown the module asked for must stay quiet");
        }
    }

    @Test
    void an_unexpected_loss_still_reaches_onLost(@TempDir Path dir) throws Exception {
        Fake target = new Fake();
        ControlServer server = ControlServer.start("t0ken", target);
        SessionFile.write(dir, new SessionFile.Handle(1L, server.port(), "t0ken",
            "0.0.0.0", 25566, "hothawk.net", System.currentTimeMillis()));

        CountDownLatch lost = new CountDownLatch(1);
        DetachedProxy proxy = DetachedProxy.adopt(dir, SessionListener.NONE, lost::countDown);

        server.close();

        assertTrue(lost.await(5, TimeUnit.SECONDS), "the module was never told the proxy went away");
        proxy.close();
    }
}
