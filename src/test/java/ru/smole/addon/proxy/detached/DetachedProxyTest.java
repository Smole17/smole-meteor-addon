package ru.smole.addon.proxy.detached;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.smole.addon.proxy.ClientId;
import ru.smole.addon.proxy.ProxyState;
import ru.smole.addon.proxy.SessionListener;

class DetachedProxyTest {

    private static final class Fake implements ControlServer.Target {
        volatile boolean swapped;
        final AtomicInteger statusCalls = new AtomicInteger();

        @Override
        public ProxyState state() {
            statusCalls.incrementAndGet();
            return ProxyState.listening("hothawk.net").withClient(ClientId.PRIMARY, true);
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
     * both halves of that guarantee: the one status call adopt makes is the only one ever
     * made, and an event broadcast afterward still reaches the cached snapshot.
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
                assertEquals(1, target.statusCalls.get(), "state() must never ask the child for a fresh snapshot");
            }
        }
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
