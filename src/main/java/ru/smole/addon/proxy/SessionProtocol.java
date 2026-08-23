package ru.smole.addon.proxy;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Set;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.PacketType;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ClientboundPingPacket;
import net.minecraft.network.protocol.common.CommonPacketTypes;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundPongPacket;
import net.minecraft.network.protocol.configuration.ConfigurationPacketTypes;
import net.minecraft.network.protocol.game.ClientboundContainerClosePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.GamePacketTypes;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerInputPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.network.protocol.login.LoginPacketTypes;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.Vec3;

/**
 * Everything the proxy knows about the conversation: where each client stands in the
 * Login → Configuration → Game progression, where the player is, what the server has been
 * told, and what has to be said to keep the client that is not driving in step.
 *
 * <p>State is held per client rather than in "active" and "inactive" slots. The original
 * keeps the latter and never swaps them when control moves; that survives only because
 * control there moves solely on a disconnect, by which time both clients sit in the same
 * phase. Manual handover makes the distinction real.
 */
public final class SessionProtocol {

    public enum Phase {
        LOGIN,
        CONFIGURATION,
        GAME
    }

    public enum Destination {
        SERVER,
        PRIMARY,
        SECONDARY
    }

    public record Outbound(Destination destination, PacketData packet) {
    }

    /**
     * The protocol's verdict on one client frame. {@code relayToServer} is a veto, not a
     * routing decision: {@code false} means the proxy must swallow this frame even though
     * its sender is active right now — the only two cases are a duplicate ping/keep-alive
     * answer (a second client answering the same id) and our own synthetic teleport ack.
     * It says nothing about frames from an <em>inactive</em> client: this class still
     * reports {@code true} for those, because deciding not to send them to the server is
     * the caller's job, not this one's. See {@link #onClientFrame}.
     */
    public record Decision(boolean relayToServer, List<Outbound> extras) {
        static final Decision RELAY = new Decision(true, List.of());
        static final Decision DROP = new Decision(false, List.of());

        static Decision relayWith(Outbound extra) {
            return new Decision(true, List.of(extra));
        }
    }

    /**
     * The teleport id the mirror packets carry. A server counts its own up from zero, so an
     * ack bearing this one can only be an answer to us and is never relayed.
     */
    public static final int SYNTHETIC_TELEPORT_ID = 0x4000_0000;

    private final ProtocolIds ids;
    private final boolean inspect;
    private final PendingReplies replies = new PendingReplies();
    private final EnumMap<ClientId, ClientState> clients = new EnumMap<>(ClientId.class);

    private int threshold = FrameCodec.NO_COMPRESSION;
    private double x;
    private double y;
    private double z;
    private float yaw;
    private float pitch;
    private int openContainerId = -1;
    private int serverSlot = -1;
    private Input serverInput = Input.EMPTY;

    private static final class ClientState {
        Phase in = Phase.LOGIN;
        Phase out = Phase.LOGIN;
        int slot = -1;
        Input input = Input.EMPTY;
        int lastMoveId = -1;
        byte[] lastMovePayload;
    }

    public SessionProtocol(ProtocolIds ids) {
        this(ids, true);
    }

    /**
     * A protocol that relays and nothing else. Every id this class reads belongs to the
     * version the client is built against, and a pair ViaFabricPlus has translated to the
     * version the server runs does not use those numbers — reading them there would be
     * reading someone else's ids into someone else's packets. {@code ids} is left null
     * deliberately: anything that reaches for one outside the guards fails loudly rather
     * than quietly acting on a packet it misread.
     */
    public static SessionProtocol opaque() {
        return new SessionProtocol(null, false);
    }

    private SessionProtocol(ProtocolIds ids, boolean inspect) {
        this.ids = ids;
        this.inspect = inspect;
        for (ClientId client : ClientId.values()) clients.put(client, new ClientState());
    }

    public void setThreshold(int threshold) {
        this.threshold = threshold;
    }

    public int threshold() {
        return threshold;
    }

    public Phase phaseIn(ClientId client) {
        return clients.get(client).in;
    }

    public Phase phaseOut(ClientId client) {
        return clients.get(client).out;
    }

    /** A frame from the server. It is broadcast by the caller; this only reads it. */
    public List<Outbound> onServerFrame(byte[] body, ClientId active, boolean bothLive) throws IOException {
        if (!inspect) return List.of();

        int id = FrameCodec.peekId(body, threshold);

        switch (clients.get(active).in) {
            case LOGIN -> {
                // the login sequence is driven by ProxySession, before this class sees traffic
            }
            case CONFIGURATION -> {
                if (id == cfg(ConfigurationPacketTypes.CLIENTBOUND_FINISH_CONFIGURATION)) {
                    for (ClientState state : clients.values()) state.in = Phase.GAME;
                } else if (bothLive && id == cfg(CommonPacketTypes.CLIENTBOUND_PING)) {
                    replies.track(PendingReplies.Kind.PING, ping(body));
                } else if (bothLive && id == cfg(CommonPacketTypes.CLIENTBOUND_KEEP_ALIVE)) {
                    replies.track(PendingReplies.Kind.KEEP_ALIVE, keepAlive(body));
                }
            }
            case GAME -> {
                if (id == game(GamePacketTypes.CLIENTBOUND_START_CONFIGURATION)) {
                    for (ClientState state : clients.values()) state.in = Phase.CONFIGURATION;
                } else if (id == game(GamePacketTypes.CLIENTBOUND_OPEN_SCREEN)) {
                    openContainerId = Payloads.leadingVarInt(FrameCodec.decode(body, threshold).payload());
                } else if (id == game(GamePacketTypes.CLIENTBOUND_CONTAINER_CLOSE)) {
                    openContainerId = -1;
                } else if (bothLive && id == game(CommonPacketTypes.CLIENTBOUND_PING)) {
                    replies.track(PendingReplies.Kind.PING, ping(body));
                } else if (bothLive && id == game(CommonPacketTypes.CLIENTBOUND_KEEP_ALIVE)) {
                    replies.track(PendingReplies.Kind.KEEP_ALIVE, keepAlive(body));
                }
            }
        }
        return List.of();
    }

    /**
     * A frame from one of the clients. This decides only whether the protocol itself
     * objects to the frame reaching the server ({@link Decision#relayToServer}) and what
     * extra packets, if any, the frame requires ({@link Decision#extras}) — it is not the
     * authority on <em>who</em> gets relayed. That gate is the caller's: only the active
     * client's frames are ever sent on to the server, so a {@code RELAY} verdict for an
     * inactive client's frame is expected and is silently dropped by the caller. {@code
     * isActive} is threaded through anyway, because some of this class's own bookkeeping —
     * the pending-reply veto, and the shadow of what the server has actually been told —
     * only makes sense once a frame is known to have reached the server.
     */
    public Decision onClientFrame(ClientId from, byte[] body, boolean isActive, boolean bothLive) throws IOException {
        if (!inspect) return Decision.RELAY;

        ClientState state = clients.get(from);
        int id = FrameCodec.peekId(body, threshold);

        return switch (state.out) {
            case LOGIN -> onLoginFrame(state, id);
            case CONFIGURATION -> onConfigurationFrame(from, state, id, body, isActive);
            case GAME -> onGameFrame(from, state, id, body, isActive);
        };
    }

    /**
     * Control moved to {@code newActive}: bring the server up to that client's state.
     *
     * <p>What is worth saying depends on the phase that client is sending in. Control moves on
     * a manual swap as well as on a disconnect, and either can land while the clients are in
     * configuration — the initial registry sync on a large server, or a server-initiated
     * {@code start_configuration} mid-game. Play ids emitted into a configuration-phase stream
     * are read by the server as whatever configuration packet carries that number, and the
     * account is disconnected for it.
     */
    public List<Outbound> onControlChange(ClientId newActive) {
        if (!inspect) return List.of();

        return switch (clients.get(newActive).out) {
            // Nothing this class synthesises exists in login, and nothing is outstanding yet.
            case LOGIN -> List.of();
            // A container, a slot, an input and a movement all mean nothing in configuration.
            // What the server is still waiting for is the whole of the resync there.
            case CONFIGURATION -> heldAnswers(newActive, cfg(CommonPacketTypes.SERVERBOUND_PONG),
                cfg(CommonPacketTypes.SERVERBOUND_KEEP_ALIVE));
            case GAME -> gameResync(newActive);
        };
    }

    /** The ping and keep-alive answers this client gave while inactive, in one phase's ids. */
    private List<Outbound> heldAnswers(ClientId newActive, int pongId, int keepAliveId) {
        List<Outbound> out = new ArrayList<>();
        for (PendingReplies.Reply reply : replies.takeUnrelayedAnswersOf(newActive)) {
            switch (reply.kind()) {
                case PING -> out.add(toServer(pongId,
                    Payloads.encode(ServerboundPongPacket.STREAM_CODEC, new ServerboundPongPacket((int) reply.id()))));
                case KEEP_ALIVE -> out.add(toServer(keepAliveId,
                    Payloads.encode(ServerboundKeepAlivePacket.STREAM_CODEC, new ServerboundKeepAlivePacket(reply.id()))));
            }
        }
        return out;
    }

    private List<Outbound> gameResync(ClientId newActive) {
        List<Outbound> out = heldAnswers(newActive, game(CommonPacketTypes.SERVERBOUND_PONG),
            game(CommonPacketTypes.SERVERBOUND_KEEP_ALIVE));

        if (openContainerId >= 0) {
            out.add(toServer(game(GamePacketTypes.SERVERBOUND_CONTAINER_CLOSE), Payloads.encode(
                ServerboundContainerClosePacket.STREAM_CODEC, new ServerboundContainerClosePacket(openContainerId))));

            byte[] close = Payloads.encode(ClientboundContainerClosePacket.STREAM_CODEC,
                new ClientboundContainerClosePacket(openContainerId));
            int closeId = game(GamePacketTypes.CLIENTBOUND_CONTAINER_CLOSE);
            out.add(new Outbound(Destination.PRIMARY, new PacketData(closeId, close)));
            out.add(new Outbound(Destination.SECONDARY, new PacketData(closeId, close)));
            openContainerId = -1;
        }

        ClientState next = clients.get(newActive);
        if (next.slot >= 0 && next.slot != serverSlot) {
            out.add(toServer(game(GamePacketTypes.SERVERBOUND_SET_CARRIED_ITEM), Payloads.encode(
                ServerboundSetCarriedItemPacket.STREAM_CODEC, new ServerboundSetCarriedItemPacket(next.slot))));
            serverSlot = next.slot;
        }
        if (!next.input.equals(serverInput)) {
            out.add(toServer(game(GamePacketTypes.SERVERBOUND_PLAYER_INPUT), Payloads.encode(
                ServerboundPlayerInputPacket.STREAM_CODEC, new ServerboundPlayerInputPacket(next.input))));
            serverInput = next.input;
        }
        if (next.lastMovePayload != null) {
            out.add(toServer(next.lastMoveId, next.lastMovePayload));
        }
        return out;
    }

    public void onClientGone(ClientId gone) {
        replies.forget(gone);
    }

    private Decision onLoginFrame(ClientState state, int id) {
        if (id == login(LoginPacketTypes.SERVERBOUND_LOGIN_ACKNOWLEDGED)) {
            state.in = Phase.CONFIGURATION;
            state.out = Phase.CONFIGURATION;
        }
        return Decision.RELAY;
    }

    private Decision onConfigurationFrame(ClientId from, ClientState state, int id, byte[] body, boolean isActive)
        throws IOException {
        if (id == cfg(ConfigurationPacketTypes.SERVERBOUND_FINISH_CONFIGURATION)) {
            state.out = Phase.GAME;
            return Decision.RELAY;
        }
        // Here isActive genuinely feeds the veto: the server wants exactly one answer per id,
        // and PendingReplies relays only the active client's first one, remembering the rest
        // for onControlChange to replay if control ever moves to whoever gave them.
        if (id == cfg(CommonPacketTypes.SERVERBOUND_PONG)) {
            return relayIf(replies.onAnswer(PendingReplies.Kind.PING, pong(body), from, isActive));
        }
        if (id == cfg(CommonPacketTypes.SERVERBOUND_KEEP_ALIVE)) {
            return relayIf(replies.onAnswer(PendingReplies.Kind.KEEP_ALIVE, keepAliveAnswer(body), from, isActive));
        }
        return Decision.RELAY;
    }

    private Decision onGameFrame(ClientId from, ClientState state, int id, byte[] body, boolean isActive)
        throws IOException {
        if (id == game(GamePacketTypes.SERVERBOUND_CONFIGURATION_ACKNOWLEDGED)) {
            state.out = Phase.CONFIGURATION;
            return Decision.RELAY;
        }
        if (id == game(GamePacketTypes.SERVERBOUND_ACCEPT_TELEPORTATION)) {
            int teleport = Payloads.decode(ServerboundAcceptTeleportationPacket.STREAM_CODEC,
                FrameCodec.decode(body, threshold).payload()).getId();
            return teleport == SYNTHETIC_TELEPORT_ID ? Decision.DROP : Decision.RELAY;
        }
        if (id == game(GamePacketTypes.SERVERBOUND_MOVE_PLAYER_POS)
            || id == game(GamePacketTypes.SERVERBOUND_MOVE_PLAYER_POS_ROT)
            || id == game(GamePacketTypes.SERVERBOUND_MOVE_PLAYER_ROT)) {
            return onMove(from, state, id, body, isActive);
        }
        // Same veto as the configuration phase: isActive decides whether this answer is the
        // one PendingReplies relays now, or one it holds for onControlChange to replay later.
        if (id == game(CommonPacketTypes.SERVERBOUND_PONG)) {
            return relayIf(replies.onAnswer(PendingReplies.Kind.PING, pong(body), from, isActive));
        }
        if (id == game(CommonPacketTypes.SERVERBOUND_KEEP_ALIVE)) {
            return relayIf(replies.onAnswer(PendingReplies.Kind.KEEP_ALIVE, keepAliveAnswer(body), from, isActive));
        }
        if (id == game(GamePacketTypes.SERVERBOUND_CONTAINER_CLOSE)) {
            return onContainerClose(from, body, isActive);
        }
        // Unlike the veto above, isActive here never changes relayToServer — it always stays
        // RELAY, because dropping an inactive client's frame is the caller's job (see
        // onClientFrame). isActive only decides whether serverSlot/serverInput — this
        // class's shadow of what the server has actually been told — advance, since that
        // shadow must track the active client, not whichever one happened to send last.
        if (id == game(GamePacketTypes.SERVERBOUND_SET_CARRIED_ITEM)) {
            int slot = Payloads.decode(ServerboundSetCarriedItemPacket.STREAM_CODEC,
                FrameCodec.decode(body, threshold).payload()).getSlot();
            state.slot = slot;
            if (isActive) serverSlot = slot;
            return Decision.RELAY;
        }
        if (id == game(GamePacketTypes.SERVERBOUND_PLAYER_INPUT)) {
            Input input = Payloads.decode(ServerboundPlayerInputPacket.STREAM_CODEC,
                FrameCodec.decode(body, threshold).payload()).input();
            state.input = input;
            if (isActive) serverInput = input;
            return Decision.RELAY;
        }
        return Decision.RELAY;
    }

    private Decision onMove(ClientId from, ClientState state, int id, byte[] body, boolean isActive) throws IOException {
        byte[] payload = FrameCodec.decode(body, threshold).payload();
        state.lastMoveId = id;
        state.lastMovePayload = payload;

        if (!isActive) return Decision.RELAY;

        if (id == game(GamePacketTypes.SERVERBOUND_MOVE_PLAYER_POS)) {
            ServerboundMovePlayerPacket.Pos move = Payloads.decode(ServerboundMovePlayerPacket.Pos.STREAM_CODEC, payload);
            x = move.getX(x);
            y = move.getY(y);
            z = move.getZ(z);
        } else if (id == game(GamePacketTypes.SERVERBOUND_MOVE_PLAYER_POS_ROT)) {
            ServerboundMovePlayerPacket.PosRot move =
                Payloads.decode(ServerboundMovePlayerPacket.PosRot.STREAM_CODEC, payload);
            x = move.getX(x);
            y = move.getY(y);
            z = move.getZ(z);
            yaw = move.getYRot(yaw);
            pitch = move.getXRot(pitch);
        } else {
            ServerboundMovePlayerPacket.Rot move = Payloads.decode(ServerboundMovePlayerPacket.Rot.STREAM_CODEC, payload);
            yaw = move.getYRot(yaw);
            pitch = move.getXRot(pitch);
        }

        ClientState other = clients.get(from.opposite());
        if (other.in != Phase.GAME) return Decision.RELAY;

        ClientboundPlayerPositionPacket mirror = new ClientboundPlayerPositionPacket(
            SYNTHETIC_TELEPORT_ID,
            new PositionMoveRotation(new Vec3(x, y, z), Vec3.ZERO, yaw, pitch),
            Set.of());
        return Decision.relayWith(new Outbound(destinationOf(from.opposite()),
            new PacketData(game(GamePacketTypes.CLIENTBOUND_PLAYER_POSITION),
                Payloads.encode(ClientboundPlayerPositionPacket.STREAM_CODEC, mirror))));
    }

    private Decision onContainerClose(ClientId from, byte[] body, boolean isActive) throws IOException {
        int containerId = Payloads.decode(ServerboundContainerClosePacket.STREAM_CODEC,
            FrameCodec.decode(body, threshold).payload()).getContainerId();
        if (!isActive) return Decision.RELAY;

        openContainerId = -1;
        if (clients.get(from.opposite()).in != Phase.GAME) return Decision.RELAY;

        return Decision.relayWith(new Outbound(destinationOf(from.opposite()),
            new PacketData(game(GamePacketTypes.CLIENTBOUND_CONTAINER_CLOSE),
                Payloads.encode(ClientboundContainerClosePacket.STREAM_CODEC,
                    new ClientboundContainerClosePacket(containerId)))));
    }

    private long ping(byte[] body) throws IOException {
        return Payloads.decode(ClientboundPingPacket.STREAM_CODEC, FrameCodec.decode(body, threshold).payload()).getId();
    }

    private long keepAlive(byte[] body) throws IOException {
        return Payloads.decode(ClientboundKeepAlivePacket.STREAM_CODEC, FrameCodec.decode(body, threshold).payload()).getId();
    }

    private long pong(byte[] body) throws IOException {
        return Payloads.decode(ServerboundPongPacket.STREAM_CODEC, FrameCodec.decode(body, threshold).payload()).getId();
    }

    private long keepAliveAnswer(byte[] body) throws IOException {
        return Payloads.decode(ServerboundKeepAlivePacket.STREAM_CODEC, FrameCodec.decode(body, threshold).payload()).getId();
    }

    private static Decision relayIf(boolean relay) {
        return relay ? Decision.RELAY : Decision.DROP;
    }

    private static Outbound toServer(int id, byte[] payload) {
        return new Outbound(Destination.SERVER, new PacketData(id, payload));
    }

    private static Destination destinationOf(ClientId client) {
        return client == ClientId.PRIMARY ? Destination.PRIMARY : Destination.SECONDARY;
    }

    private int game(PacketType<?> type) {
        return ids.id(ConnectionProtocol.PLAY, type);
    }

    private int cfg(PacketType<?> type) {
        return ids.id(ConnectionProtocol.CONFIGURATION, type);
    }

    private int login(PacketType<?> type) {
        return ids.id(ConnectionProtocol.LOGIN, type);
    }
}
