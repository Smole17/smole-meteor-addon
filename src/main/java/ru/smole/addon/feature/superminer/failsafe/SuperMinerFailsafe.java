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

/**
 * The Minecraft-facing half of the failsafe layer: it translates packets and world
 * state into the pure detectors' vocabulary and applies whatever they decide. Every
 * judgement lives in {@link FailsafeArbiter}, {@link RotationProbe},
 * {@link TeleportProbe}, {@link ProximityProbe} and {@link MiningFatigueProbe}, which
 * are unit-tested; this class is deliberately only plumbing.
 *
 * <h2>Why packets are queued instead of handled where they arrive</h2>
 * Meteor fires {@code PacketEvent.Receive} on the netty thread. Reading the world or
 * the player there is a data race, so {@link #onPacket} does nothing but translate
 * the packet into a {@link ServerMove} and queue it; {@link #tick} drains the queue
 * on the client thread.
 *
 * <h2>Why "before" is the PREVIOUS tick's state</h2>
 * By the time we drain the queue the packet has already been applied to the player on
 * the client thread — so the live rotation IS the forced one and comparing the two
 * would always read zero. The comparison base has to be the state from before the
 * packet landed, which this class snapshots at the end of every tick.
 *
 * <h2>Why the camera is handed back on a forced rotation</h2>
 * Two reasons, and they are the same fix. Dragging the head back to our aim within
 * ~40 ms is superhuman and is precisely how a staff check is meant to be answered
 * wrongly; it also makes Grim's {@code BadPacketsB} ("the server rotated you and you
 * never echoed it") fire. And it destroys our own evidence: the probe asks "is the
 * head still displaced a moment later", to which a tracker that fights back always
 * answers no. So a suspicious server rotation releases the camera for the length of
 * the confirmation window whether or not the failsafe layer is even enabled.
 */
public final class SuperMinerFailsafe {

    /** Everything the layer needs from the module's settings, resolved per tick. */
    public record Config(
        boolean enabled,
        /** The group-wide reaction. Only detectors left on
         *  {@link ReactionOverride#Default} actually get it — ask
         *  {@link #reactionFor} rather than reading this directly. */
        FailsafeReaction reaction,
        /** The reaction pinned to each detector, already resolved through
         *  {@link ReactionOverride}. A type missing from the map falls back to
         *  {@link #reaction}, which is what an unconfigured detector does. */
        Map<FailsafeType, FailsafeReaction> perTypeReactions,
        boolean rotationCheck,
        boolean teleportCheck,
        boolean proximityCheck,
        /** Skip players on Meteor's friends list when deciding who is standing
         *  nearby. Only meaningful while {@link #proximityCheck} is on. */
        boolean ignoreFriends,
        boolean worldChangeCheck,
        boolean serverScreenCheck,
        boolean chatCheck,
        /** Trip while Mining Fatigue is on the player. */
        boolean miningFatigueCheck,
        /** Independent of {@link #enabled}: never fight a server-imposed look. */
        boolean respectServerRotation,
        float rotationThresholdDeg,
        /** How far back a rotation counts as one we recently held — see
         *  {@link RotationHistory}. 0 disables echo suppression. */
        long rotationEchoWindowMs,
        double teleportThresholdBlocks,
        /** Bar for a same-world teleport whose destination is OUTSIDE the mining
         *  area. Lower than the in-area bar: a mine reset never puts you there. */
        double teleportEscapeBlocks,
        double proximityRadius,
        long proximityHoldMs,
        long confirmMs,
        long reactDelayMs,
        long reactDelayRandomMs,
        long pauseMs,
        /** Commits inside {@link #escalateWindowMs} that promote a Pause to a
         *  Disable. Answering repeated probes with identical pauses is a stronger
         *  signal than the one the arbiter's jitter exists to hide. */
        int escalateTrips,
        long escalateWindowMs,
        /** Chat suspicions inside {@link #chatNoiseWindowMs} that disarm the chat
         *  detector for the session. */
        int chatNoiseTrips,
        long chatNoiseWindowMs,
        /** How far apart two chat suspicions must be to count as separate
         *  occurrences toward {@link #chatNoiseTrips} rather than the same burst —
         *  see {@link ChatNoisePolicy}. One full commit window, so a burst of lines
         *  typed in the same few seconds is one occurrence. */
        long chatNoiseSpacingMs
    ) {
        /** The reaction in force for one detector: its own pin, or the group-wide
         *  reaction when it has none. Every consumer of a reaction must come through
         *  here — reading {@link #reaction} directly would silently ignore the pin. */
        public FailsafeReaction reactionFor(FailsafeType type) {
            FailsafeReaction pinned = perTypeReactions == null ? null : perTypeReactions.get(type);
            return pinned == null ? reaction : pinned;
        }
    }

    /** A server-imposed move or look, flattened out of the two packet types that
     *  carry one. Relative components are resolved against our own last-known state
     *  when the queue is drained — an ordinary relative correction must not read as
     *  a teleport. */
    private record ServerMove(
        boolean hasPos, double x, double y, double z,
        boolean relX, boolean relY, boolean relZ,
        boolean hasRot, float yaw, float pitch,
        boolean relYaw, boolean relPitch
    ) {}

    /** "Is this destination inside the configured mining area?" — asked of the
     *  module, because {@code MiningArea} is a runtime type and this class must not
     *  reach into it. Always true when {@code use-area} is off.
     *
     *  <p>Implementations MUST ignore {@code y}. The operator's mine resets by
     *  teleporting them 10-60 blocks straight up, in the same world, every cycle —
     *  vertical displacement IS the reset's own signature, not a staff {@code /tp}.
     *  A 3D containment test would read every reset as "left the area" and hand
     *  {@link TeleportScopePolicy} its short escape bar on the reset itself,
     *  tripping the failsafe on the very thing it must stay quiet for. So this test
     *  is horizontal on purpose: X and Z decide whether a destination is inside the
     *  mine, Y never does. A staff {@code /tp} worth reacting to moves a player
     *  sideways, so the horizontal-only test still catches it; a cross-world
     *  {@code /tp} is caught by the world-change detector before this test is ever
     *  reached, so it never has to answer for one either. The parameter stays even
     *  though the only implementation ignores it — dropping it would make the call
     *  site read like a 2D test by accident rather than a deliberate one. */
    @FunctionalInterface
    public interface AreaTest {
        boolean insideArea(double x, double y, double z);
    }

    private static final long NEVER = Long.MIN_VALUE;
    /** Cap on the queue, so a disconnect storm cannot grow it without bound while
     *  no client tick is running to drain it. */
    private static final int MAX_QUEUED = 64;
    /** A position-and-look packet that moves the player at least this far is a
     *  RELOCATION — a warp, a spawn, a mine reset — and the rotation it carries is
     *  part of arriving somewhere, not somebody turning your head. Deliberately
     *  small: staff probes rotate a player where they stand. */
    private static final double RELOCATION_BLOCKS = 1.0;
    /** Camera grace for a server look we decided was NOT an intervention — an echo of
     *  our own rotation, or the look that came with a relocation. Long enough that the
     *  next few movement packets carry the server's angle back to it (which is all
     *  {@code BadPacketsB} asks), short enough not to cost half a second of mining on
     *  every mine reset. An intervention gets the full confirmation window instead. */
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
    /** The group-wide reaction as of the last tick, so {@link #holdsControl} — which
     *  the caller asks without passing the config — knows whether standing still is
     *  even wanted. */
    private FailsafeReaction lastReaction = FailsafeReaction.Pause;
    /** The per-detector pins as of the last tick, alongside {@link #lastReaction} and
     *  for the same reason: the freeze applies while a suspicion is merely PENDING,
     *  and which reaction that suspicion carries now depends on which detector
     *  raised it. Empty means every detector is on the group-wide reaction. */
    private Map<FailsafeType, FailsafeReaction> lastReactions = Map.of();

    private final FailsafeHistory commits = new FailsafeHistory();
    /** The reaction {@link #commit} actually applied, which is not the configured
     *  one once escalation has promoted it. */
    private FailsafeReaction effectiveReaction = FailsafeReaction.Pause;
    /** When the last commit happened, for the diagnostics token. */
    private long lastCommitMs = NEVER;
    /** The escalation window from the last config seen, so the diagnostics token can
     *  report the same count the promotion rule uses. */
    private long lastEscalateWindowMs = 900_000L;
    /** The escalation trip count from the last config seen, so the diagnostics token
     *  can print the denominator of the spec's {@code esc:n/3} even though
     *  {@code FS_ESCALATE_TRIPS} is private to the module. Mirrors
     *  {@link #lastEscalateWindowMs}'s pattern; initialised to the same value the
     *  constant holds. */
    private int lastEscalateTrips = 3;

    private final FailsafeHistory chatSuspicions = new FailsafeHistory();
    private boolean chatDisarmed;
    private boolean chatDisarmReported;
    /** When the last chat suspicion that COUNTED toward the noise valve happened —
     *  see {@link ChatNoisePolicy}. Not every suspicion moves this; only ones the
     *  policy judged distinct from the last counted one. */
    private long lastChatSuspicionCountedMs = ChatNoisePolicy.NEVER;

    private boolean primed;
    private float prevYaw, prevPitch;
    private double prevX, prevY, prevZ;

    /** Set on the netty thread by {@link #onServerScreen}, consumed on the client
     *  thread by {@link #tick}. volatile for the same reason the packet queue is
     *  concurrent: the two threads are genuinely different. */
    private volatile long pendingScreenAtMs = NEVER;

    /**
     * @param chat user-visible reporting (a chat line)
     */
    public SuperMinerFailsafe(Minecraft mc, Random random, Consumer<String> chat,
                              AreaTest areaTest) {
        this.mc = mc;
        this.arbiter = new FailsafeArbiter(random);
        this.chat = chat;
        this.areaTest = areaTest;
    }

    // =========================================================================
    // Netty thread
    // =========================================================================

    /** Translate and queue. Touches nothing but the packet. */
    public void onPacket(Packet<?> packet) {
        ServerMove move = translate(packet);
        if (move == null) return;
        if (inbox.size() >= MAX_QUEUED) inbox.poll();
        inbox.add(move);
    }

    /**
     * The server opened a container on us. Netty thread — the mixin behind
     * {@code InventoryOpenEvent} injects at the HEAD of {@code onOpenScreen}, before
     * {@code NetworkThreadUtils.forceMainThread}, so this must touch nothing but a
     * field. A later stamp simply overwrites an unconsumed earlier one; a burst of
     * menus is one intervention.
     */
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

    // =========================================================================
    // Client thread
    // =========================================================================

    /** The world went away under us — a warp, a dimension change, a server move. */
    public void onWorldChange(Config cfg, long nowMs) {
        if (!cfg.enabled() || !cfg.worldChangeCheck()) return;
        arbiter.suspect(FailsafeType.WORLD_CHANGE, nowMs, cfg.reactDelayMs(), cfg.reactDelayRandomMs());
    }

    /**
     * A chat line was aimed at us. Client thread — Meteor posts
     * {@code ReceiveMessageEvent} from the chat HUD, so unlike the packet and screen
     * paths this one needs no queue.
     *
     * <p>The valve is the reason this trigger is safe to offer at all. Whether a
     * line "names you" is decided by a rule this addon cannot audit against an
     * unknown server: an auto-sell plugin broadcasting {@code <you> sold 1000$} once
     * a minute contains your name, and {@code ChatWatch} documents that a custom
     * chat format reads your own outgoing messages back as mentions. Either would
     * wedge the module permanently, and the failure would present to the operator as
     * "it mysteriously stopped mining". Counting SUSPICIONS rather than commits lets
     * the valve close before the escalation in {@link #commit} turns the noise into
     * a shutdown.
     *
     * <p>The valve itself must never cancel the reaction it exists to permit.
     * {@link FailsafeArbiter#suspect} already collapses a burst of lines into one
     * queued commit, so counting every mention — rather than every DISTINCT
     * occurrence, per {@link ChatNoisePolicy} — closed the valve on the third line
     * of the canonical staff burst, at the exact moment a commit was already armed
     * for it, and withdrawing at that point emptied the arbiter and erased the
     * commit outright. This method no longer withdraws: {@link #chatDisarmed}
     * stops all FUTURE mentions at the guard above, and the mention that closes
     * the valve returns immediately below instead of reaching
     * {@link FailsafeArbiter#suspect} — arming a suspicion here would be exactly
     * the next commit {@link EscalationPolicy} needs to promote a Pause into a
     * Disable, turning the valve's own closure into the shutdown it exists to
     * prevent. Neither of those touches a suspicion an EARLIER, still-pending
     * mention already queued in the arbiter; that one is left to commit like any
     * other, which is what keeps a real staff burst intact.
     */
    public void onChatMention(Config cfg, long nowMs) {
        if (!cfg.enabled() || !cfg.chatCheck() || chatDisarmed) return;

        if (ChatNoisePolicy.countsAsDistinct(lastChatSuspicionCountedMs, nowMs, cfg.chatNoiseSpacingMs())) {
            lastChatSuspicionCountedMs = nowMs;
            chatSuspicions.record(nowMs);
            if (chatSuspicions.countWithin(cfg.chatNoiseWindowMs(), nowMs) >= cfg.chatNoiseTrips()) {
                chatDisarmed = true;
                // Return, don't fall through to arbiter.suspect below. The valve
                // must close ONE COMMIT BEFORE escalation, not after: this is the
                // mention that would otherwise arm the next commit, and that next
                // commit is exactly the one EscalationPolicy promotes to Disable.
                // Do NOT withdraw instead of returning — FailsafeArbiter#suspect
                // already dedups by type, so a genuine staff burst is a single
                // queued suspicion by the time it gets here, and withdrawing would
                // erase the very reaction this valve exists to let through.
                return;
            }
        }
        // Raised on every mention regardless of whether it counted toward the valve:
        // the arbiter's own de-duplication (one queued suspicion per type) is exactly
        // what makes a burst commit once, and that has nothing to do with the noise
        // valve's separate judgement about whether to keep the detector armed.
        arbiter.suspect(FailsafeType.CHAT_MENTION, nowMs,
            cfg.reactDelayMs(), cfg.reactDelayRandomMs());
    }

    /** True exactly once, on the first tick after the valve closed, so the caller can
     *  report it. Silence here would be the worst possible outcome: a disarmed
     *  detector that nobody knows is disarmed. */
    public boolean pollChatDisarmed() {
        if (!chatDisarmed || chatDisarmReported) return false;
        chatDisarmReported = true;
        return true;
    }

    /**
     * One client tick. Call before the module decides anything.
     *
     * @return the failsafe that committed on this tick, or null
     */
    public FailsafeType tick(Config cfg, long nowMs) {
        lastReaction = cfg.reaction();
        lastReactions = cfg.perTypeReactions() == null ? Map.of() : cfg.perTypeReactions();
        lastEscalateWindowMs = cfg.escalateWindowMs();
        lastEscalateTrips = cfg.escalateTrips();

        LocalPlayer player = mc.player;
        if (player == null) {
            // No player means no comparison base. Forget the snapshot too: keeping
            // a pre-disconnect position would make the first tick after rejoining
            // look like a teleport across half the world.
            inbox.clear();
            rotationHistory.reset();
            worldProbe.reset();
            fatigueProbe.reset();
            primed = false;
            pendingScreenAtMs = NEVER;
            return null;
        }

        float curYaw = player.getYRot();
        float curPitch = player.getXRot();
        double curX = player.getX(), curY = player.getY(), curZ = player.getZ();

        // The world is resolved before anything else, and a change ends the tick.
        // Every downstream comparison in this class is against the previous tick's
        // position or rotation, and neither survives a world boundary: coordinates
        // in two worlds are not commensurable, and the rotation arriving with a
        // spawn is part of arriving, not somebody turning your head. Taking the
        // same exit as an unprimed tick re-bases both against the world we are
        // actually in now.
        String worldKey = mc.level == null ? null : mc.level.dimension().identifier().toString();
        if (worldProbe.observe(worldKey) == WorldChangeProbe.Verdict.CHANGED) {
            // Cleared, not drained: the queue holds the transition itself. Netty can
            // push the arrival packet a moment after this line, which is exactly why
            // the snapshot below has to happen too — next tick compares that packet
            // against a base taken in the NEW world and correctly finds no jump.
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

        if (!primed) {                       // nothing to compare against yet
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

                // Two independent questions, and conflating them is what made this
                // check fire on things nobody did:
                //
                //   1. Did the server move my head at all? -> hand the camera back.
                //   2. Did somebody CHOOSE where it went?  -> arm the failsafe.
                //
                // The first is just "differs from where my head is", which is what
                // `suspicious` answers. The second is much narrower, and fails for
                // two reasons that have nothing to do with staff:
                boolean intervention = suspicious
                    // A relocation. Every position-and-look packet carries a rotation,
                    // so a warp, a spawn or a mine reset lifting the player back to
                    // the top would read as "someone turned my head" every cycle. A
                    // staff check turns you where you STAND.
                    && moved < RELOCATION_BLOCKS
                    // An echo. The server's copy of our rotation is always at least a
                    // round trip stale, and a setback or a resync hands that stale
                    // copy straight back. At 450-750 deg/s a single tick of lag is
                    // already three times the default threshold, so without this the
                    // check trips on every setback the server ever sends.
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
                // The head came back on its own: a resync, or the deliberate bait of
                // rotating a player and rotating them straight back. Reacting to that
                // is the confession, so withdraw and stay quiet.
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
            // The distance test gates the friends lookup, never the reverse.
            // getPlayers() is every player on the server, while isFriend is a
            // linear scan of the friends list with a string compare per entry;
            // only the handful actually inside the radius pay for it.
            if (cfg.ignoreFriends() && Friends.get().isFriend(other)) continue;
            nearby.add(other.getId());
        }
        if (proximityProbe.tick(nearby, nowMs, cfg.proximityHoldMs())) {
            arbiter.suspect(FailsafeType.PLAYER_NEARBY, nowMs, cfg.reactDelayMs(), cfg.reactDelayRandomMs());
        }
    }

    /**
     * Mining Fatigue on the player — see {@link MiningFatigueProbe} for why that is
     * worth stopping for.
     *
     * <p>Runs every tick, including while a reaction is still being served — the
     * probe, not this method, decides when an answered episode is worth raising
     * again, and it needs to keep seeing the effect to notice it go away. An effect
     * that expires inside the confirmation window has explained itself, and the
     * withdrawal below is what makes that cost nothing.
     *
     * <p>What the episode then looks like is the graduated response the rest of the
     * layer already uses: trip, pause, resume, and if the debuff is still there when
     * mining restarts, trip again, until {@link EscalationPolicy} decides on its own
     * terms that somebody is working on this client.
     */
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
        // AlertOnly is exempt from PROMOTION (see EscalationPolicy), but that
        // exemption is hollow if its commits still fill the ledger the promotion
        // rule reads: fifteen minutes of tuning thresholds in AlertOnly at or above
        // the trip count would auto-promote the very next Pause commit straight to
        // Disable. Only reactions that can themselves be escalated get counted, and
        // that is asked of the DETECTOR that committed, not of the group: pinning
        // one noisy check to AlertOnly must not quietly arm the escalation of every
        // other one.
        FailsafeReaction configured = cfg.reactionFor(type);
        if (configured != FailsafeReaction.AlertOnly) commits.record(nowMs);

        int commitsInWindow = commits.countWithin(cfg.escalateWindowMs(), nowMs);
        FailsafeReaction reaction = EscalationPolicy.decide(configured, commitsInWindow, cfg.escalateTrips());
        boolean escalated = reaction != configured;
        effectiveReaction = reaction;

        if (reaction == FailsafeReaction.Pause) resumeAtMs = nowMs + cfg.pauseMs();

        // Tell the probe its episode has been answered, so the still-present effect
        // does not re-suspect on the very next tick. A Pause re-arms when it expires
        // — a debuff still on us when mining restarts must trip again rather than be
        // mined through. Anything else serves no pause and so has no moment to
        // re-arm at: only the effect going away ends that episode, which is what
        // keeps an AlertOnly pin from repeating one alert for the effect's whole
        // duration.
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

        // Sampled once per tick because that is the rate vanilla sends movement
        // packets, so these are the values the server has actually seen. Skipped
        // while a confirmation window is open: inside it the head is wherever the
        // server put it, and letting a forced angle into the history would make the
        // next packet carrying that same angle look like an echo of our own.
        if (!rotationProbe.armed()) rotationHistory.record(yaw, pitch, nowMs);
    }

    // =========================================================================
    // Queries
    // =========================================================================

    /**
     * True while the module must keep its hands off — no camera, no keys. Covers
     * three states: the grace after a server-imposed look, the freeze while a
     * suspicion is being weighed (the reference macros stop moving the instant
     * anything is suspected), and a Pause reaction being served.
     */
    public boolean holdsControl(long nowMs) {
        // The camera grace applies whatever the reaction is: it belongs to
        // respect-server-rotation, not to the failsafe, and not fighting a forced
        // look is worth doing even when nothing is going to react to it.
        if (nowMs < cameraFreeUntilMs) return true;
        // A Pause being served. Tested BEFORE any reaction check and with none of
        // its own: resumeAtMs is only ever set by a commit whose resolved reaction
        // was already Pause, so the reaction question has been answered. It also
        // must not be re-asked — once detectors carry their own pins the group-wide
        // reaction can be AlertOnly while the detector that committed was pinned to
        // Pause, and asking again would drop the pause on the floor.
        if (nowMs < resumeAtMs) return true;
        // The freeze while a suspicion is being weighed. AlertOnly means exactly
        // what it says — report and carry on mining — and with per-detector pins
        // that judgement belongs to whichever detector is actually waiting, not to
        // the group.
        return arbiter.pending(nowMs) && reactionOfPending() != FailsafeReaction.AlertOnly;
    }

    /** The reaction carried by the suspicion currently queued, or the group-wide one
     *  when nothing is. Resolved from the last tick's settings because
     *  {@link #holdsControl} is asked between ticks and has no config to read. */
    private FailsafeReaction reactionOfPending() {
        FailsafeType waiting = arbiter.peek();
        if (waiting == null) return lastReaction;
        FailsafeReaction pinned = lastReactions.get(waiting);
        return pinned == null ? lastReaction : pinned;
    }

    /** The last committed failsafe, for diagnostics. */
    public FailsafeType committed() {
        return committed;
    }

    /**
     * One diag-line token: what committed last, how long ago, and the two pieces of
     * state that are otherwise invisible — whether the chat detector disarmed itself
     * and how close the escalation is to promoting the reaction.
     *
     * <p>Silence is the correct behaviour of every detector here, which is also what
     * a dead one looks like. This token is the difference.
     */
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

    /** The reaction actually in force for the last commit. Not the same as the
     *  setting once repeats have promoted a Pause to a Disable — the caller must ask
     *  here rather than reading the setting, or it will pause when the layer already
     *  decided to stop. */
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
