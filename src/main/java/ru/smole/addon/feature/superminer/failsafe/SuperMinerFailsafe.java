package ru.smole.addon.feature.superminer.failsafe;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;

import meteordevelopment.meteorclient.systems.friends.Friends;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerRotationPacket;
import net.minecraft.world.entity.Relative;
import ru.smole.addon.feature.superminer.runtime.ServerAim;

public final class SuperMinerFailsafe {

    public record Config(
        boolean enabled,
        FailsafeReaction reaction,
        Map<FailsafeType, FailsafeReaction> perTypeReactions,
        boolean rotationCheck,
        boolean teleportCheck,
        boolean proximityCheck,
        boolean ignoreFriends,
        boolean worldChangeCheck,
        boolean serverScreenCheck,
        boolean chatCheck,
        boolean miningFatigueCheck,
        boolean respectServerRotation,
        float rotationThresholdDeg,
        long rotationEchoWindowMs,
        double teleportThresholdBlocks,
        double teleportEscapeBlocks,
        double proximityRadius,
        long proximityHoldMs,
        long confirmMs,
        long reactDelayMs,
        long reactDelayRandomMs,
        long pauseMs,
        int escalateTrips,
        long escalateWindowMs,
        int chatNoiseTrips,
        long chatNoiseWindowMs,
        long chatNoiseSpacingMs
    ) {
        public FailsafeReaction reactionFor(FailsafeType type) {
            FailsafeReaction pinned = perTypeReactions == null ? null : perTypeReactions.get(type);
            return pinned == null ? reaction : pinned;
        }
    }

    private record ServerMove(
        boolean hasPos, double x, double y, double z,
        boolean relX, boolean relY, boolean relZ,
        boolean hasRot, float yaw, float pitch,
        boolean relYaw, boolean relPitch
    ) {}

    @FunctionalInterface
    public interface AreaTest {
        boolean insideArea(double x, double y, double z);
    }

    private static final long NEVER = Long.MIN_VALUE;
    private static final int MAX_QUEUED = 64;
    private static final double RELOCATION_BLOCKS = 1.0;
    private static final long ECHO_CAMERA_GRACE_MS = 150L;

    private final Minecraft mc;
    private final FailsafeArbiter arbiter;
    private final RotationProbe rotationProbe = new RotationProbe();
    private final RotationHistory rotationHistory = new RotationHistory();
    private final TeleportProbe teleportProbe = new TeleportProbe();
    private final ProximityProbe proximityProbe = new ProximityProbe();
    private final WorldChangeProbe worldProbe = new WorldChangeProbe();
    private final MiningFatigueProbe fatigueProbe = new MiningFatigueProbe();
    private final AreaTest areaTest;
    private final Consumer<String> chat;
    private final Queue<ServerMove> inbox = new ConcurrentLinkedQueue<>();

    private FailsafeType committed;
    private long resumeAtMs = NEVER;
    private long cameraFreeUntilMs = NEVER;
    private FailsafeReaction lastReaction = FailsafeReaction.Pause;
    private Map<FailsafeType, FailsafeReaction> lastReactions = Map.of();

    private final FailsafeHistory commits = new FailsafeHistory();
    private FailsafeReaction effectiveReaction = FailsafeReaction.Pause;
    private long lastCommitMs = NEVER;
    private long lastEscalateWindowMs = 900_000L;
    private int lastEscalateTrips = 3;

    private final FailsafeHistory chatSuspicions = new FailsafeHistory();
    private boolean chatDisarmed;
    private boolean chatDisarmReported;
    private long lastChatSuspicionCountedMs = ChatNoisePolicy.NEVER;

    private boolean primed;
    private float prevYaw, prevPitch;
    private double prevX, prevY, prevZ;

    private volatile long pendingScreenAtMs = NEVER;

    public SuperMinerFailsafe(Minecraft mc, Random random, Consumer<String> chat,
                              AreaTest areaTest) {
        this.mc = mc;
        this.arbiter = new FailsafeArbiter(random);
        this.chat = chat;
        this.areaTest = areaTest;
    }

    public void onPacket(Packet<?> packet) {
        ServerMove move = translate(packet);
        if (move == null) return;
        if (inbox.size() >= MAX_QUEUED) inbox.poll();
        inbox.add(move);
    }

    public void onServerScreen(long nowMs) {
        pendingScreenAtMs = nowMs;
    }

    private static ServerMove translate(Packet<?> packet) {
        if (packet instanceof ClientboundPlayerPositionPacket p) {
            PositionMoveRotation c = p.change();
            Set<Relative> rel = p.relatives();
            return new ServerMove(
                true, c.position().x, c.position().y, c.position().z,
                rel.contains(Relative.X), rel.contains(Relative.Y), rel.contains(Relative.Z),
                true, c.yRot(), c.xRot(),
                rel.contains(Relative.Y_ROT), rel.contains(Relative.X_ROT));
        }
        if (packet instanceof ClientboundPlayerRotationPacket p) {
            return new ServerMove(
                false, 0, 0, 0, false, false, false,
                true, p.yRot(), p.xRot(), p.relativeY(), p.relativeX());
        }
        return null;
    }

    public void onWorldChange(Config cfg, long nowMs) {
        if (!cfg.enabled() || !cfg.worldChangeCheck()) return;
        arbiter.suspect(FailsafeType.WORLD_CHANGE, nowMs, cfg.reactDelayMs(), cfg.reactDelayRandomMs());
    }

    public void onChatMention(Config cfg, long nowMs) {
        if (!cfg.enabled() || !cfg.chatCheck() || chatDisarmed) return;

        if (ChatNoisePolicy.countsAsDistinct(lastChatSuspicionCountedMs, nowMs, cfg.chatNoiseSpacingMs())) {
            lastChatSuspicionCountedMs = nowMs;
            chatSuspicions.record(nowMs);
            if (chatSuspicions.countWithin(cfg.chatNoiseWindowMs(), nowMs) >= cfg.chatNoiseTrips()) {
                chatDisarmed = true;
                return;
            }
        }
        arbiter.suspect(FailsafeType.CHAT_MENTION, nowMs,
            cfg.reactDelayMs(), cfg.reactDelayRandomMs());
    }

    public boolean pollChatDisarmed() {
        if (!chatDisarmed || chatDisarmReported) return false;
        chatDisarmReported = true;
        return true;
    }

    public FailsafeType tick(Config cfg, long nowMs) {
        lastReaction = cfg.reaction();
        lastReactions = cfg.perTypeReactions() == null ? Map.of() : cfg.perTypeReactions();
        lastEscalateWindowMs = cfg.escalateWindowMs();
        lastEscalateTrips = cfg.escalateTrips();

        LocalPlayer player = mc.player;
        if (player == null) {
            inbox.clear();
            rotationHistory.reset();
            worldProbe.reset();
            fatigueProbe.reset();
            primed = false;
            pendingScreenAtMs = NEVER;
            return null;
        }

        float curYaw = ServerAim.yaw(player.getYRot());
        float curPitch = ServerAim.pitch(player.getXRot());
        double curX = player.getX(), curY = player.getY(), curZ = player.getZ();

        String worldKey = mc.level == null ? null : mc.level.dimension().identifier().toString();
        if (worldProbe.observe(worldKey) == WorldChangeProbe.Verdict.CHANGED) {
            inbox.clear();
            teleportProbe.reset();
            rotationProbe.reset();
            rotationHistory.reset();
            if (cfg.enabled() && cfg.worldChangeCheck()) {
                arbiter.suspect(FailsafeType.WORLD_CHANGE, nowMs,
                    cfg.reactDelayMs(), cfg.reactDelayRandomMs());
            }
            snapshot(curYaw, curPitch, curX, curY, curZ, nowMs);
            return null;
        }

        if (!primed) {
            snapshot(curYaw, curPitch, curX, curY, curZ, nowMs);
            inbox.clear();
            return null;
        }

        if (pendingScreenAtMs != NEVER) {
            pendingScreenAtMs = NEVER;
            if (cfg.enabled() && cfg.serverScreenCheck()) {
                arbiter.suspect(FailsafeType.SERVER_SCREEN, nowMs,
                    cfg.reactDelayMs(), cfg.reactDelayRandomMs());
            }
        }

        drainInbox(cfg, nowMs);
        resolveVerdicts(cfg, nowMs, curYaw, curPitch, curX, curY, curZ);
        checkProximity(cfg, nowMs, player);
        checkMiningFatigue(cfg, nowMs, player);

        FailsafeType commit = cfg.enabled() ? arbiter.poll(nowMs) : null;
        if (commit != null) commit(cfg, nowMs, commit, curX, curY, curZ);

        snapshot(curYaw, curPitch, curX, curY, curZ, nowMs);
        return commit;
    }

    private void drainInbox(Config cfg, long nowMs) {
        ServerMove m;
        while ((m = inbox.poll()) != null) {
            double ax = 0, ay = 0, az = 0, moved = 0;
            if (m.hasPos()) {
                ax = m.relX() ? prevX + m.x() : m.x();
                ay = m.relY() ? prevY + m.y() : m.y();
                az = m.relZ() ? prevZ + m.z() : m.z();
                moved = TeleportProbe.distance(ax, ay, az, prevX, prevY, prevZ);
            }

            if (m.hasRot()) {
                float absYaw = m.relYaw() ? prevYaw + m.yaw() : m.yaw();
                float absPitch = m.relPitch() ? prevPitch + m.pitch() : m.pitch();
                boolean suspicious = RotationProbe.suspicious(absYaw, absPitch,
                    prevYaw, prevPitch, cfg.rotationThresholdDeg());

                boolean intervention = suspicious
                    && moved < RELOCATION_BLOCKS
                    && !rotationHistory.held(absYaw, absPitch, nowMs,
                           cfg.rotationEchoWindowMs(), cfg.rotationThresholdDeg());

                if (suspicious && cfg.respectServerRotation()) {
                    long grace = intervention ? cfg.confirmMs() : ECHO_CAMERA_GRACE_MS;
                    cameraFreeUntilMs = Math.max(cameraFreeUntilMs, nowMs + grace);
                }

                if (intervention) {
                    rotationProbe.onServerRotation(absYaw, absPitch, prevYaw, prevPitch, nowMs,
                        cfg.rotationThresholdDeg(), cfg.confirmMs());
                }
            }

            if (m.hasPos()) {
                TeleportScopePolicy.Decision scope = TeleportScopePolicy.decide(
                    cfg.enabled() && cfg.teleportCheck(),
                    areaTest.insideArea(ax, ay, az),
                    cfg.teleportThresholdBlocks(), cfg.teleportEscapeBlocks());
                if (scope.arm()) {
                    teleportProbe.onServerPosition(ax, ay, az, prevX, prevY, prevZ, nowMs,
                        scope.thresholdBlocks(), cfg.confirmMs());
                }
            }
        }
    }

    private void resolveVerdicts(Config cfg, long nowMs, float curYaw, float curPitch,
                                 double curX, double curY, double curZ) {
        RotationProbe.Verdict rot = rotationProbe.poll(nowMs, curYaw, curPitch, cfg.rotationThresholdDeg());
        if (cfg.enabled() && cfg.rotationCheck()) {
            switch (rot) {
                case PERSISTED -> arbiter.suspect(FailsafeType.FORCED_ROTATION, nowMs,
                    cfg.reactDelayMs(), cfg.reactDelayRandomMs());
                case REVERTED -> arbiter.withdraw(FailsafeType.FORCED_ROTATION);
                default -> { }
            }
        }

        TeleportProbe.Verdict tp = teleportProbe.poll(nowMs, curX, curY, curZ);
        if (cfg.enabled() && cfg.teleportCheck()) {
            switch (tp) {
                case PERSISTED -> arbiter.suspect(FailsafeType.TELEPORT, nowMs,
                    cfg.reactDelayMs(), cfg.reactDelayRandomMs());
                case REVERTED -> arbiter.withdraw(FailsafeType.TELEPORT);
                default -> { }
            }
        }
    }

    private void checkProximity(Config cfg, long nowMs, LocalPlayer self) {
        if (!cfg.enabled() || !cfg.proximityCheck() || mc.level == null) {
            return;
        }
        double radiusSq = cfg.proximityRadius() * cfg.proximityRadius();
        List<Integer> nearby = new ArrayList<>();
        for (AbstractClientPlayer other : mc.level.players()) {
            if (other == self) continue;
            if (other.distanceToSqr(self) > radiusSq) continue;
            if (cfg.ignoreFriends() && Friends.get().isFriend(other)) continue;
            nearby.add(other.getId());
        }
        if (proximityProbe.tick(nearby, nowMs, cfg.proximityHoldMs())) {
            arbiter.suspect(FailsafeType.PLAYER_NEARBY, nowMs, cfg.reactDelayMs(), cfg.reactDelayRandomMs());
        }
    }

    private void checkMiningFatigue(Config cfg, long nowMs, LocalPlayer self) {
        if (!cfg.enabled() || !cfg.miningFatigueCheck()) return;

        switch (fatigueProbe.observe(self.hasEffect(MobEffects.MINING_FATIGUE), nowMs)) {
            case PRESENT -> arbiter.suspect(FailsafeType.MINING_FATIGUE, nowMs,
                cfg.reactDelayMs(), cfg.reactDelayRandomMs());
            case CLEARED -> arbiter.withdraw(FailsafeType.MINING_FATIGUE);
            default -> { }
        }
    }

    private void commit(Config cfg, long nowMs, FailsafeType type,
                        double x, double y, double z) {
        committed = type;
        lastCommitMs = nowMs;
        FailsafeReaction configured = cfg.reactionFor(type);
        if (configured != FailsafeReaction.AlertOnly) commits.record(nowMs);

        int commitsInWindow = commits.countWithin(cfg.escalateWindowMs(), nowMs);
        FailsafeReaction reaction = EscalationPolicy.decide(configured, commitsInWindow, cfg.escalateTrips());
        boolean escalated = reaction != configured;
        effectiveReaction = reaction;

        if (reaction == FailsafeReaction.Pause) resumeAtMs = nowMs + cfg.pauseMs();

        if (type == FailsafeType.MINING_FATIGUE) {
            fatigueProbe.handled(reaction == FailsafeReaction.Pause
                ? resumeAtMs : MiningFatigueProbe.UNTIL_CLEARED);
        }

        String where = String.format(java.util.Locale.ROOT, "%.0f %.0f %.0f", x, y, z);
        chat.accept("SuperMiner failsafe: " + type.label()
            + " (" + reaction + (escalated ? ", escalated" : "") + ") at " + where);
    }

    private void snapshot(float yaw, float pitch, double x, double y, double z, long nowMs) {
        prevYaw = yaw;
        prevPitch = pitch;
        prevX = x;
        prevY = y;
        prevZ = z;
        primed = true;

        if (!rotationProbe.armed()) rotationHistory.record(yaw, pitch, nowMs);
    }

    public boolean holdsControl(long nowMs) {
        if (nowMs < cameraFreeUntilMs) return true;
        if (nowMs < resumeAtMs) return true;
        return arbiter.pending(nowMs) && reactionOfPending() != FailsafeReaction.AlertOnly;
    }

    private FailsafeReaction reactionOfPending() {
        FailsafeType waiting = arbiter.peek();
        if (waiting == null) return lastReaction;
        FailsafeReaction pinned = lastReactions.get(waiting);
        return pinned == null ? lastReaction : pinned;
    }

    public FailsafeType committed() {
        return committed;
    }

    public String diagToken(long nowMs) {
        StringBuilder sb = new StringBuilder();
        if (committed == null) {
            sb.append("none");
        } else {
            sb.append(committed.label().replace(' ', '-'))
              .append('@').append((nowMs - lastCommitMs) / 1000L).append('s');
        }
        if (chatDisarmed) sb.append(" chat:off");
        sb.append(" esc:").append(commits.countWithin(lastEscalateWindowMs, nowMs))
          .append('/').append(lastEscalateTrips);
        return sb.toString();
    }

    public FailsafeReaction effectiveReaction() {
        return effectiveReaction;
    }

    public void reset() {
        inbox.clear();
        arbiter.reset();
        rotationProbe.reset();
        rotationHistory.reset();
        teleportProbe.reset();
        proximityProbe.reset();
        worldProbe.reset();
        fatigueProbe.reset();
        committed = null;
        resumeAtMs = NEVER;
        cameraFreeUntilMs = NEVER;
        primed = false;
        commits.reset();
        effectiveReaction = FailsafeReaction.Pause;
        lastCommitMs = NEVER;
        pendingScreenAtMs = NEVER;
        chatSuspicions.reset();
        chatDisarmed = false;
        chatDisarmReported = false;
        lastChatSuspicionCountedMs = ChatNoisePolicy.NEVER;
    }
}
