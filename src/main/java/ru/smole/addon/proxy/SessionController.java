package ru.smole.addon.proxy;

import java.io.IOException;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import ru.smole.addon.SmoleAddon;

/**
 * The session's single thread of decision. Every link pushes events here and nothing else
 * touches the state below, so there is exactly one place where "who is driving" is known.
 */
public final class SessionController {

    public sealed interface Event
        permits ClientFrame, ServerFrame, ClientGone, ServerGone, SwapRequest, StopRequest {
    }

    public record ClientFrame(ClientId from, byte[] body) implements Event {
    }

    public record ServerFrame(byte[] body) implements Event {
    }

    public record ClientGone(ClientId client) implements Event {
    }

    public record ServerGone() implements Event {
    }

    public record SwapRequest() implements Event {
    }

    public record StopRequest() implements Event {
    }

    private final SessionProtocol protocol;
    private final EnumMap<ClientId, FrameSink> clients = new EnumMap<>(ClientId.class);
    private final FrameSink server;
    private final SessionListener listener;
    private final BlockingQueue<Event> events;
    private final EnumSet<ClientId> live = EnumSet.allOf(ClientId.class);

    private ClientId active = ClientId.PRIMARY;

    public SessionController(SessionProtocol protocol, Map<ClientId, FrameSink> clients, FrameSink server,
        SessionListener listener) {
        this(protocol, clients, server, listener, new LinkedBlockingQueue<>());
    }

    public SessionController(SessionProtocol protocol, Map<ClientId, FrameSink> clients, FrameSink server,
        SessionListener listener, BlockingQueue<Event> events) {
        this.protocol = protocol;
        this.clients.putAll(clients);
        this.server = server;
        this.listener = listener;
        this.events = events;
    }

    public void post(Event event) {
        events.add(event);
    }

    public ClientId active() {
        return active;
    }

    public boolean isLive(ClientId client) {
        return live.contains(client);
    }

    /** Drains events on the calling thread until the session ends. */
    public void run() {
        try {
            while (handle(events.take())) {
                // keep going
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            closeEverything();
        }
    }

    private boolean handle(Event event) {
        try {
            return switch (event) {
                case ClientFrame frame -> onClientFrame(frame);
                case ServerFrame frame -> onServerFrame(frame);
                case ClientGone gone -> onClientGone(gone.client());
                case ServerGone ignored -> end("the server closed the connection");
                case SwapRequest ignored -> onSwap();
                case StopRequest ignored -> end("stopped");
            };
        } catch (IOException | RuntimeException e) {
            // The decode path runs the game's own codecs over bytes that came off a socket;
            // a truncated payload makes those codecs throw unchecked (IndexOutOfBoundsException,
            // DecoderException), not IOException, so both are routed through the same teardown.
            SmoleAddon.LOG.warn("DualClient: malformed frame, ending the session", e);
            return end("protocol error: " + e.getMessage());
        }
    }

    private boolean onClientFrame(ClientFrame frame) throws IOException {
        if (!live.contains(frame.from())) return true;

        boolean isActive = frame.from() == active;
        SessionProtocol.Decision decision = protocol.onClientFrame(frame.from(), frame.body(), isActive, bothLive());
        emit(decision.extras());
        if (isActive && decision.relayToServer()) server.send(frame.body());
        return true;
    }

    private boolean onServerFrame(ServerFrame frame) throws IOException {
        emit(protocol.onServerFrame(frame.body(), active, bothLive()));
        for (ClientId client : live) clients.get(client).send(frame.body());
        return true;
    }

    private boolean onClientGone(ClientId client) {
        if (!live.remove(client)) return true;

        clients.get(client).close();
        protocol.onClientGone(client);
        listener.onClientLeft(client);

        if (live.isEmpty()) return end("both clients disconnected");
        if (active == client) takeControl(client.opposite());
        return true;
    }

    private boolean onSwap() {
        if (live.size() < 2) return true;
        takeControl(active.opposite());
        return true;
    }

    private void takeControl(ClientId newActive) {
        active = newActive;
        emit(protocol.onControlChange(newActive));
        listener.onControlChanged(newActive);
    }

    private void emit(List<SessionProtocol.Outbound> extras) {
        for (SessionProtocol.Outbound outbound : extras) {
            byte[] frame = FrameCodec.encode(outbound.packet(), protocol.threshold());
            switch (outbound.destination()) {
                case SERVER -> server.send(frame);
                case PRIMARY -> sendIfLive(ClientId.PRIMARY, frame);
                case SECONDARY -> sendIfLive(ClientId.SECONDARY, frame);
            }
        }
    }

    private void sendIfLive(ClientId client, byte[] frame) {
        if (live.contains(client)) clients.get(client).send(frame);
    }

    private boolean bothLive() {
        return live.size() == ClientId.values().length;
    }

    private boolean end(String reason) {
        listener.onSessionEnded(reason);
        return false;
    }

    /**
     * Closes the sockets rather than dropping queue ends: a client whose peer vanished
     * without a FIN is parked inside a socket read, and only closing it wakes that thread.
     */
    private void closeEverything() {
        for (FrameSink sink : clients.values()) sink.close();
        server.close();
    }
}
