package ru.smole.addon.proxy.detached;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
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
    void losing_the_channel_is_reported_once() throws Exception {
        CountDownLatch lost = new CountDownLatch(1);
        ControlServer server = ControlServer.start("t0ken", new Fake());
        ControlClient client = ControlClient.connect(server.port(), "t0ken", SessionListener.NONE, lost::countDown);

        server.close();

        assertTrue(lost.await(5, TimeUnit.SECONDS), "the module was never told the proxy went away");
        client.close();
    }
}
