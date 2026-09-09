package ru.smole.addon.feature;

import meteordevelopment.meteorclient.events.entity.player.SendMovementPacketsEvent;
import meteordevelopment.meteorclient.events.game.GameJoinedEvent;
import meteordevelopment.meteorclient.events.game.GameLeftEvent;
import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.events.meteor.KeyInputEvent;
import meteordevelopment.meteorclient.events.meteor.MouseClickEvent;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.widgets.WLabel;
import meteordevelopment.meteorclient.gui.widgets.WWidget;
import meteordevelopment.meteorclient.gui.widgets.containers.WHorizontalList;
import meteordevelopment.meteorclient.gui.widgets.pressable.WButton;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.misc.Names;
import meteordevelopment.meteorclient.utils.misc.input.KeyAction;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.world.level.block.Block;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.event.inventory.InventoryOpenEvent;
import ru.smole.addon.event.network.DisconnectEvent;
import ru.smole.addon.feature.superminer.AimStallPolicy;
import ru.smole.addon.feature.superminer.BlockEval;
import ru.smole.addon.feature.superminer.BlockReachPolicy;
import ru.smole.addon.feature.superminer.BreakAimConePolicy;
import ru.smole.addon.feature.superminer.BreakRateLimiter;
import ru.smole.addon.feature.superminer.CursorGrabPolicy;
import ru.smole.addon.feature.superminer.DriftField;
import ru.smole.addon.feature.superminer.ListMode;
import ru.smole.addon.feature.superminer.MinerState;
import ru.smole.addon.feature.superminer.RelocationWatch;
import ru.smole.addon.feature.superminer.WalkFutilityPolicy;
import ru.smole.addon.feature.superminer.failsafe.FailsafeCommandRunner;
import ru.smole.addon.feature.superminer.failsafe.FailsafeReaction;
import ru.smole.addon.feature.superminer.failsafe.FailsafeType;
import ru.smole.addon.feature.superminer.failsafe.SuperMinerFailsafe;
import ru.smole.addon.feature.superminer.notify.ChatWatch;
import ru.smole.addon.feature.superminer.notify.NotifyEvent;
import ru.smole.addon.feature.superminer.runtime.*;

import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

public class SuperMiner extends Module {

    private static final int STUCK_BREAK_TICKS = 20;
    private static final int STUCK_BREAK_SLACK = 2;

    private static final float FS_ROTATION_DEG = 10f;
    private static final long FS_ROTATION_ECHO_MS = 1000L;
    private static final double FS_TELEPORT_BLOCKS = 100.0;
    private static final double FS_TELEPORT_ESCAPE_BLOCKS = 10.0;
    private static final double FS_PLAYER_RADIUS = 4.0;
    private static final int FS_PLAYER_HOLD_MS = 6000;
    private static final int FS_CONFIRM_MS = 500;
    private static final int FS_REACT_DELAY_MS = 2000;
    private static final int FS_REACT_DELAY_RANDOM_MS = 1500;
    private static final int FS_PAUSE_SECONDS = 30;
    private static final int FS_ESCALATE_TRIPS = 3;
    private static final long FS_ESCALATE_WINDOW_MS = 900_000L;
    private static final int FS_CHAT_NOISE_TRIPS = 3;
    private static final long FS_CHAT_NOISE_WINDOW_MS = 300_000L;
    private static final long FS_CHAT_NOISE_SPACING_MS = FS_REACT_DELAY_MS + FS_REACT_DELAY_RANDOM_MS;

    /**
     * Built through {@link #profile()} from a field initialiser, so a subclass can pick its
     * profile without every field that depends on {@code cfg} moving into the constructor.
     * Calling an overridable method from an initialiser is safe here for one reason only:
     * the override returns a constant and reads no field of its own. Keep it that way.
     */
    final MinerSettings cfg = new MinerSettings(settings, profile());

    protected MinerSettings.Profile profile() {
        return MinerSettings.Profile.MINER;
    }

    final SessionLimiter sessionLimiter = new SessionLimiter(cfg);

    final MiningArea area = new MiningArea(cfg);
    final BlockScanner scanner = new BlockScanner(cfg, area);

    /**
     * One noise source, two consumers: the selector's tiebreak and the descent threshold.
     * Shared deliberately — two independent fields would let the heading and the layer
     * order drift out of sympathy with each other, which reads as two machines, not one.
     */
    final DriftField drift = new DriftField(new Random());

    final DescentGovernor descent = new DescentGovernor(cfg, scanner,
        () -> this.stateMachine.state() == MinerState.MINING, drift);

    final MinerExclusions exclusions = new MinerExclusions();

    final MinerDiagnostics diag = new MinerDiagnostics(cfg, descent, exclusions,
        () -> this.stateMachine.state());

    private final ToolSwapper tools = new ToolSwapper(cfg, diag);
    private long bpsWatchId = Long.MIN_VALUE;
    /** The block type under the watch, kept because by the time it breaks it is air. */
    private int bpsWatchType = -1;
    /** What the tool said that block would take, to weigh the break against. */
    private int bpsWatchPredicted = 0;
    private double bpsWatchOffAxis = 0;
    private boolean bpsWatchDoor = false;
    private String bpsWatchDoorId = null;

    final AscentGovernor ascent = new AscentGovernor(cfg, scanner, descent, diag,
        () -> this.stateMachine.state() == MinerState.MINING
            || this.stateMachine.strandedEscaping());

    private final ManualObserver manualObserver = new ManualObserver();

    final HeadDriver head = new HeadDriver(cfg, scanner, diag);
    private volatile SuperMinerFailsafe failsafeLayer;

    private final FailsafeCommandRunner failsafeCommandRunner = new FailsafeCommandRunner(
        () -> cfg.failsafeCommands.get(),
        line -> CommandSink.send(line, "failsafe command"));

    private final MinerNotifications notifications = new MinerNotifications(
        cfg, diag.blockedSinceBreak,
        now -> failsafeLayer != null && failsafeLayer.holdsControl(now),
        sessionLimiter::elapsedMs);

    final BreakDriver breaker = new BreakDriver(cfg, scanner);

    final Walker walker = new Walker(cfg, head, diag);

    final TargetSelector selector = new TargetSelector(cfg, scanner, descent, exclusions, head, diag, ascent, drift);

    final PathPilot path = new PathPilot(cfg, scanner, walker, head, diag);

    private int stuckWatchTicks = 0;
    private long aimWatchId = Long.MIN_VALUE;
    private int aimWatchTicks = 0;

    private final RelocationWatch relocation = new RelocationWatch();
    private boolean relocated = false;

    private String lastScreenName = null;

    /**
     * Set once onActivate got past the mutual-exclusion check. onDeactivate is reachable
     * for a session that never began — the check toggles the module back off from inside
     * onActivate — and must not tear down a failsafe, a path service or a session limiter
     * that were never started.
     */
    private boolean sessionBegan = false;

    final BreakRateLimiter breakRate = new BreakRateLimiter();

    final PositionBreaker positionBreaker =
        new PositionBreaker(cfg, scanner, exclusions, diag, breakRate, w -> recordBreak(w, true));

    private final MinerStateMachine stateMachine = new MinerStateMachine(
        cfg, area, scanner, descent, ascent, selector, head, walker, breaker, path, diag,
        positionBreaker, breakRate, this::dryBreakTicks);

    public SuperMiner() {
        this("super-miner", "Mines blocks with realistic head movement pattern like a real player.");
    }

    protected SuperMiner(String name, String description) {
        super(SmoleAddon.CATEGORY, name, description);
        descent.bindAscent(ascent::ascendNow);
        descent.bindWalkHold(selector::walkMassHoldsFloor);
        head.setPace(new HeadDriver.Pace() {
            @Override public MinerState state() { return stateMachine.state(); }
            @Override public float sweepStepSpeed() { return stateMachine.sweepStepSpeed(); }
        });
        path.wire(selector, () -> stateMachine.state() == MinerState.WALKING);
    }

    @Override
    public WWidget getWidget(GuiTheme theme) {
        WHorizontalList list = theme.horizontalList();
        WLabel spent = list.add(theme.label(sessionBudgetLabel())).widget();
        WButton reset = list.add(theme.button("Reset session hours")).expandCellX().right().widget();
        reset.tooltip = "Give the hours budget back and cancel any session-end shutdown already under way.";
        reset.action = () -> {
            sessionLimiter.resetBudget(nowMs());
            spent.set(sessionBudgetLabel());
        };
        return list;
    }

    private String sessionBudgetLabel() {
        double hours = sessionLimiter.elapsedMs(nowMs()) / 3_600_000.0;
        double limit = cfg.sessionLimitHours.get();
        return limit > 0
            ? String.format(Locale.ROOT, "Session: %.1f/%.1f h", hours, limit)
            : String.format(Locale.ROOT, "Session: %.1f h (no limit)", hours);
    }

    @Override
    public String getInfoString() {
        String stateTag = switch (stateMachine.state()) {
            case IDLE -> "Idle";
            case MINING -> "Mining";
            case WALKING -> "Walk";
            case RETURNING -> "Return";
        };
        return stateTag + " [" + scanner.blocks.size() + "]";
    }

    @Override
    public void onActivate() {
        for (Module other : Modules.get().getAll()) {
            if (other != this && other instanceof SuperMiner && other.isActive()) {
                warning(other.name + " is already driving the head and the body — turn it off first.");
                toggle();
                return;
            }
        }
        sessionBegan = true;
        stateMachine.reset();
        scanner.reset();
        drift.reset();

        diag.reset();
        bpsWatchId = Long.MIN_VALUE;
        aimWatchId = Long.MIN_VALUE;
        aimWatchTicks = 0;
        bpsWatchDoor = false;
        bpsWatchDoorId = null;
        stuckWatchTicks = 0;
        relocation.reset();
        relocated = false;

        walker.reset();
        manualObserver.reset();

        breaker.reset();
        positionBreaker.reset();
        breakRate.reset();

        path.reset();

        head.reset();
        if (failsafeLayer == null) {
            failsafeLayer = new SuperMinerFailsafe(mc, new Random(), ChatUtils::warning,
                (x, y, z) -> area.contains(BlockPos.containing(
                    x, (area.minY() + area.maxY()) / 2.0, z)));
        }
        failsafeLayer.reset();

        exclusions.reset();
        stuckWatchTicks = 0;
        aimWatchTicks = 0;
        descent.reset(mc.player != null ? mc.player.blockPosition().getY() : Integer.MIN_VALUE);
        ascent.reset();
        selector.reset();

        sessionLimiter.onActivate(nowMs());
        notifications.startSession(nowMs());
        diag.logConfig();
    }

    @Override
    public void onDeactivate() {
        if (!sessionBegan) return;
        sessionBegan = false;
        sessionLimiter.onDeactivate(nowMs());
        notifications.endSession(nowMs());

        stateMachine.shutdown();
        positionBreaker.shutdown();
        scanner.blocks.clear();
        scanner.blockSet.clear();
        head.restoreOnDeactivate();
        // restoreOnDeactivate() already released ServerAim; release() only clears a
        // flag, so calling it again here is deliberate and idempotent, not an ordering
        // dependency between the two methods — keep both if either one changes.
        ServerAim.release();
        if (failsafeLayer != null) failsafeLayer.reset();
        failsafeCommandRunner.onDeactivate();

        path.shutdown();
        walker.releaseAllKeys();
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        head.driveRotation = false;

        long notifyNow = nowMs();

        if (mc.player == null || mc.level == null) return;

        if (relocation.poll(mc.level.dimension().identifier().toString(),
                mc.player.getX(), mc.player.getY(), mc.player.getZ())) relocated = true;

        notifications.recordPosition(mc.player.getX(), mc.player.getY(), mc.player.getZ());
        notifications.poll(notifyNow);

        boolean screenOpen = mc.gui.screen() != null || mc.gui.overlay() != null;
        if (mc.gui.screen() != null) lastScreenName = mc.gui.screen().getClass().getSimpleName();
        if (!cfg.debugObserveManual.get()
            && CursorGrabPolicy.mustRegrab(screenOpen, mc.mouseHandler != null && mc.mouseHandler.isMouseGrabbed())) {
            diag.cursorGrabs++;
            if (CursorGrab.force(mc)) {
                SmoleAddon.LOG.info("[SuperMiner] cursor was ungrabbed with no screen open"
                        + " — grab forced back (last screen: {}, window focused: {})",
                    lastScreenName == null ? "none seen this activation" : lastScreenName,
                    mc.isWindowActive());
            }
        }

        breaker.sampleLatch();
        if (breaker.attackLatched && stateMachine.state() == MinerState.MINING && cfg.diagnostics.get()) diag.latchTicks++;

        if (cfg.debugObserveManual.get()) { manualObserver.tick(); return; }

        long failsafeNow = nowMs();
        boolean failsafeHeldControlBeforeTick = failsafeLayer != null && failsafeLayer.holdsControl(failsafeNow);
        FailsafeType tripped = failsafeLayer == null ? null
            : failsafeLayer.tick(failsafeConfig(), failsafeNow);
        diag.failsafeToken = failsafeLayer == null ? "off" : failsafeLayer.diagToken(failsafeNow);
        String cmdToken = failsafeCommandRunner.diagToken();
        if (!cmdToken.isEmpty()) diag.failsafeToken += " " + cmdToken;
        if (failsafeLayer != null && failsafeLayer.pollChatDisarmed()) {
            ChatUtils.warning("SuperMiner: chat failsafe disarmed — too many matches. Narrow failsafe-chat-keywords.");
            notifications.chatTriggerDisarmed(failsafeNow);
        }
        if (tripped != null) {
            boolean disabling = failsafeLayer.effectiveReaction() == FailsafeReaction.Disable;
            notifications.failsafeTripped(tripped, failsafeLayer.effectiveReaction(), disabling, failsafeNow);
            failsafeCommandRunner.onCommit(failsafeLayer.effectiveReaction(), failsafeNow,
                failsafeHeldControlBeforeTick);
        }
        switch (failsafeCommandRunner.tick(failsafeNow)) {
            case IDLE -> { }
            case RUNNING -> {
                standDown();
                return;
            }
            case FINISHED -> {
                standDown();
                toggle();
                return;
            }
        }
        if (failsafeLayer != null && failsafeLayer.holdsControl(failsafeNow)) {
            standDown();
            return;
        }

        switch (sessionLimiter.tick(failsafeNow)) {
            case RUNNING -> { }
            case SHUTTING_DOWN -> {
                standDown();
                return;
            }
            case FINISHED -> {
                standDown();
                notifications.noteSessionLimit(cfg.sessionLimitHours.get());
                toggle();
                return;
            }
        }

        if (mc.gui.screen() != null) {
            standDown();
            return;
        }

        if (mc.player.getAbilities().instabuild) return;
        if (!cfg.autoTool.get() && cfg.onlyPickaxe.get() && !isHoldingPickaxe()) return;

        if (relocated) {
            relocated = false;
            onRelocated();
        }

        BlockPos justBroke = scanner.invalidateStale();

        BlockPos underCrosshair = scanner.getCrosshairBlock();
        tools.tick(underCrosshair != null ? underCrosshair : stateMachine.targetBlock());
        if (justBroke != null) path.onBlockBrokeNear(justBroke);

        boolean brokeThisTick = false;
        if (bpsWatchId != Long.MIN_VALUE) {
            BlockPos w = BlockPos.of(bpsWatchId);
            if (mc.level.getBlockState(w).isAir()) {
                brokeThisTick = true;
            }
            if (brokeThisTick && breakByAir()) {
                // The break itself, against what the tool claimed: on a mine that takes the
                // block off the start packet these disagree by an order of magnitude, and
                // every policy keyed on break time needs to hear it. See BreakGrantWatch.
                if (bpsWatchType >= 0 && bpsWatchPredicted > 0) {
                    scanner.grants().onBreak(bpsWatchType, stuckWatchTicks + 1, bpsWatchPredicted);
                }
                notifications.recordBreak(nowMs());
                breakRate.record(BreakRateLimiter.tickOf(nowMs()));
                if (cfg.diagnostics.get()) diag.recordBreakAim(bpsWatchOffAxis, false);
                stateMachine.onBlockBroke();
                BlockPos feet = mc.player.blockPosition();
                diag.onBlockBroke(w.getX() - feet.getX(), w.getY() - feet.getY(),
                                  w.getZ() - feet.getZ());
                if (bpsWatchDoor) selector.onDoorBroke(); else selector.onGenuineBreak();
                if (cfg.diagnostics.get() && bpsWatchDoor) {
                    diag.onDoorBroke(bpsWatchDoorId, w.getX() - feet.getX(),
                                     w.getY() - feet.getY(), w.getZ() - feet.getZ());
                }
            }
        }
        BlockPos crossNow = scanner.getCrosshairBlock();
        boolean attacking = mc.options != null && mc.options.keyAttack.isDown();
        if (cfg.diagnostics.get() && attacking && stateMachine.state() == MinerState.MINING
                && (mc.hitResult == null
                    || mc.hitResult.getType() != HitResult.Type.BLOCK)) {
            diag.noBlockTargetTicks++;
        }
        boolean crossIsDoor = crossNow != null && crossNow.equals(selector.committedDoor());
        long newWatchId = (attacking && crossNow != null
                && (scanner.wantedAt(crossNow) || crossIsDoor))
            ? crossNow.asLong() : Long.MIN_VALUE;
        boolean newWatchDoor = newWatchId != Long.MIN_VALUE && crossIsDoor
            && !scanner.wantedAt(crossNow);
        String newWatchDoorId = newWatchDoor
            ? BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(crossNow).getBlock()).toString()
            : null;

        if (newWatchId != Long.MIN_VALUE && newWatchId == bpsWatchId && !brokeThisTick) {
            BlockPos wp = BlockPos.of(newWatchId);
            boolean belowFeet = wp.getY() < mc.player.blockPosition().getY();
            BlockEval held = scanner.evalAt(mc.player.blockPosition(), wp);
            int stuckLimit = Math.max(stuckBreakTicks(), held.breakTicks * STUCK_BREAK_SLACK);
            if (++stuckWatchTicks >= stuckLimit && !belowFeet) {
                // Held twice as long as the tool asks for and still solid: whatever this
                // mine was granting, it is not granting this.
                if (held.state != null && held.breakTicks > 0) {
                    scanner.grants().onRefusal(BlockScanner.typeKey(held.state), held.breakTicks);
                }
                exclusions.excludeStuck(newWatchId);
                stuckWatchTicks = 0;
                stateMachine.onBlockExcluded();
                if (cfg.diagnostics.get()) diag.stuckExcluded++;
            }
        } else {
            stuckWatchTicks = 0;
        }
        BlockPos aimed = stateMachine.state() == MinerState.MINING ? stateMachine.targetBlock() : null;
        long newAimId = aimed != null ? aimed.asLong() : Long.MIN_VALUE;
        if (newAimId != Long.MIN_VALUE && newAimId == aimWatchId && !brokeThisTick) {
            boolean aimBelowFeet = aimed.getY() < mc.player.blockPosition().getY();
            int aimLimit = Math.max(stuckBreakTicks(),
                AimStallPolicy.limit(scanner.evalAt(mc.player.blockPosition(), aimed).breakTicks));
            if (++aimWatchTicks >= aimLimit && !aimBelowFeet) {
                exclusions.excludeStuck(newAimId);
                aimWatchTicks = 0;
                stateMachine.onBlockExcluded();
                if (cfg.diagnostics.get()) diag.aimStallExcluded++;
            }
        } else {
            aimWatchTicks = 0;
        }
        aimWatchId = newAimId;

        if (newWatchId != bpsWatchId && newWatchId != Long.MIN_VALUE) {
            BlockPos opened = BlockPos.of(newWatchId);
            BlockEval e = scanner.evalAt(mc.player.blockPosition(), opened);
            bpsWatchType = e.state == null ? -1 : BlockScanner.typeKey(e.state);
            bpsWatchPredicted = e.breakTicks;
            if (cfg.diagnostics.get()) bpsWatchOffAxis = breakOffAxisDeg(opened);
        }
        bpsWatchId = newWatchId;
        bpsWatchDoor = newWatchDoor;
        bpsWatchDoorId = newWatchDoorId;

        selector.startTick();
        diag.startTick();
        // Ahead of every reader of the drift field, deliberately. DescentGovernor.leftoverMax
        // and TargetSelector.upperClear both read it, at opposite ends of this method; with
        // the advance in between them the two could decide against different caps inside one
        // tick, and only their memos stopped it. Advancing first makes one drift state per
        // tick a property of the ordering rather than of the caches.
        drift.advance(0.05);
        descent.tick();

        scanner.tickScan();
        afterScan();
        if (cfg.diagnostics.get()) diag.sampleScan(scanner.blocks.size());

        ascent.tick();

        exclusions.tick();

        if (cfg.diagnostics.get() && mc.player != null) {
            diag.descUpper = descent.upperReachableCount();
            diag.descLeftoverCap = descent.leftoverMax();
            if (descent.descendNow()) diag.descNowTicks++;
            int feetY = mc.player.blockPosition().getY();
            int atLevel = 0;
            for (BlockPos b : scanner.blocks) {
                if (Math.abs(b.getY() - feetY) <= 1) atLevel++;
            }
            diag.descLevel = atLevel;
            if (++volSampleTicks >= VOL_SAMPLE_PERIOD) {
                volSampleTicks = 0;
                diag.volProfile = volumeProfile(feetY);
            }
        }

        stateMachine.tick();
    }

    /**
     * Send the named break, now that this tick's rotation is on the wire.
     *
     * <p>Meteor posts this at the TAIL of the method that ships the movement packets, which
     * is the only point in the tick after the rotation and before the next one. The break
     * used to go out on {@code TickEvent.Pre}, ahead of the rotation, so the server judged it
     * against the previous tick's angle.
     */
    @EventHandler
    private void onSendMovementPackets(SendMovementPacketsEvent.Post event) {
        positionBreaker.drain();
    }

    static long nowMs() {
        return MinerClock.nowMs();
    }

    private void onRelocated() {
        stateMachine.onRelocated();
        descent.onRelocated(mc.player.blockPosition().getY());
        ascent.onRelocated();
        // The queued break names a position chosen from where the body USED to stand. Every
        // other chooser here is reset; leaving this one holding a stale target is how a dig
        // aimed before the move reaches Post after it.
        positionBreaker.clearQueued();
        exclusions.reset();
        selector.reset();
        head.aimRefValid = false;
        scanner.rescan();
        bpsWatchId = Long.MIN_VALUE;
        aimWatchId = Long.MIN_VALUE;
        aimWatchTicks = 0;
        bpsWatchDoor = false;
        bpsWatchDoorId = null;
        stuckWatchTicks = 0;
    }

    private boolean isHoldingPickaxe() {
        if (mc.player == null) return false;
        String itemName = mc.player.getMainHandItem().getHoverName().getString().toLowerCase();
        return itemName.contains("pickaxe");
    }

    private void standDown() {
        ServerAim.release();
        walker.releaseAllKeys();
        if (path.pathExecutor != null) path.pathExecutor.releaseAllKeys();
    }

    private SuperMinerFailsafe.Config failsafeConfig() {
        return new SuperMinerFailsafe.Config(
            cfg.failsafe.get(),
            cfg.failsafeReaction.get(),
            failsafeReactions(),
            cfg.failsafeRotationCheck.get(),
            cfg.failsafeTeleportCheck.get(),
            cfg.failsafeProximityCheck.get(),
            cfg.failsafeIgnoreFriends.get(),
            cfg.failsafeWorldChangeCheck.get(),
            cfg.failsafeServerScreenCheck.get(),
            cfg.failsafeChatCheck.get(),
            cfg.failsafeMiningFatigueCheck.get(),
            cfg.respectServerRotation.get(),
            FS_ROTATION_DEG,
            FS_ROTATION_ECHO_MS,
            FS_TELEPORT_BLOCKS,
            FS_TELEPORT_ESCAPE_BLOCKS,
            FS_PLAYER_RADIUS,
            FS_PLAYER_HOLD_MS,
            FS_CONFIRM_MS,
            FS_REACT_DELAY_MS,
            FS_REACT_DELAY_RANDOM_MS,
            FS_PAUSE_SECONDS * 1000L,
            FS_ESCALATE_TRIPS,
            FS_ESCALATE_WINDOW_MS,
            FS_CHAT_NOISE_TRIPS,
            FS_CHAT_NOISE_WINDOW_MS,
            FS_CHAT_NOISE_SPACING_MS
        );
    }

    private Map<FailsafeType, FailsafeReaction> failsafeReactions() {
        // Every check used to carry its own reaction override, and every one of them was
        // left on Default — which resolves to exactly this fallback. The per-type map stays
        // because the failsafe layer is built around it and reads a reaction per trip.
        FailsafeReaction fallback = cfg.failsafeReaction.get();
        EnumMap<FailsafeType, FailsafeReaction> m = new EnumMap<>(FailsafeType.class);
        for (FailsafeType type : FailsafeType.values()) m.put(type, fallback);
        return m;
    }

    public List<NotifyEvent.Field> statusFields() {
        return notifications.sessionFields(nowMs());
    }

    @EventHandler
    private void onPacketReceive(PacketEvent.Receive event) {
        if (event.packet instanceof ClientboundPlayerPositionPacket) relocation.onServerPosition();

        SuperMinerFailsafe f = failsafeLayer;
        if (f != null) f.onPacket(event.packet);
    }

    @EventHandler
    private void onInventoryOpen(InventoryOpenEvent event) {
        SuperMinerFailsafe f = failsafeLayer;
        if (f != null) f.onServerScreen(MinerClock.nowMs());
    }

    @EventHandler
    private void onGameJoined(GameJoinedEvent event) {
        if (failsafeLayer != null) failsafeLayer.onWorldChange(failsafeConfig(), nowMs());
    }

    @EventHandler
    private void onReceiveMessage(ReceiveMessageEvent event) {
        String line = event.getMessage().getString();
        notifications.onChatLine(line);

        SuperMinerFailsafe f = failsafeLayer;
        if (f == null || mc.player == null) return;
        if (ChatWatch.isAboutMe(line, mc.player.getGameProfile().name(), cfg.failsafeChatKeywords())) {
            f.onChatMention(failsafeConfig(), nowMs());
        }
    }

    @EventHandler
    private void onDisconnect(DisconnectEvent event) {
        notifications.onDisconnected(event.getReason(), nowMs());
    }

    @EventHandler
    private void onGameLeft(GameLeftEvent event) {
        notifications.onGameLeft();
        // The aim must not outlive the world it was published for.
        ServerAim.release();
    }

    @EventHandler
    private void onKey(KeyInputEvent event) {
        if (event.action == KeyAction.Press) addTargetedBlockToWhitelist();
    }

    @EventHandler
    private void onMouseClick(MouseClickEvent event) {
        if (event.action == KeyAction.Press) addTargetedBlockToWhitelist();
    }

    private void addTargetedBlockToWhitelist() {
        if (!cfg.selectBlockBind.get().isPressed() || mc.gui.screen() != null) return;

        HitResult hitResult = mc.hitResult;
        if (hitResult == null || hitResult.getType() != HitResult.Type.BLOCK) return;
        if (mc.level == null) return;

        BlockPos pos = ((BlockHitResult) hitResult).getBlockPos();
        Block target = mc.level.getBlockState(pos).getBlock();

        List<Block> list = cfg.whitelist.get();
        if (list.contains(target)) {
            list.remove(target);
            info("Removed " + Names.get(target) + " from the whitelist.");
        } else {
            list.add(target);
            info("Added " + Names.get(target) + " to the whitelist.");
        }

        if (cfg.listMode.get() != ListMode.Whitelist) {
            warning("list-mode is " + cfg.listMode.get() + " — the whitelist is not in use.");
        }
    }

    private final MinerRenderer renderer = new MinerRenderer(cfg, scanner, path);

    private double breakOffAxisDeg(BlockPos pos) {
        if (mc.player == null) return 180.0;
        Vec3 eye = mc.player.getEyePosition();
        Vec3 view = mc.player.getViewVector(1.0f);
        return BreakAimConePolicy.offAxisDeg(view.x, view.y, view.z,
            pos.getX() + 0.5 - eye.x, pos.getY() + 0.5 - eye.y, pos.getZ() + 0.5 - eye.z);
    }

    private static final int VOL_SAMPLE_PERIOD = 20;
    private int volSampleTicks = 0;

    private String volumeProfile(int feetY) {
        if (mc.player == null || scanner.blocks.isEmpty()) return null;
        int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
        for (BlockPos b : scanner.blocks) {
            int dy = b.getY() - feetY;
            if (dy < lo) lo = dy;
            if (dy > hi) hi = dy;
        }
        if (lo > hi) return null;
        int span = hi - lo + 1;
        if (span > 48) return null;
        int[] per = new int[span];
        Vec3 eye = mc.player.getEyePosition();
        double rangeSq = cfg.range.get() * cfg.range.get();
        int inRange = 0;
        for (BlockPos b : scanner.blocks) {
            per[b.getY() - feetY - lo]++;
            if (BlockReachPolicy.nearestDistSq(eye.x, eye.y, eye.z,
                    b.getX(), b.getY(), b.getZ()) <= rangeSq) inRange++;
        }
        StringBuilder sb = new StringBuilder(64);
        BlockPos at = mc.player.blockPosition();
        sb.append("vol ").append(scanner.blocks.size())
          .append(" @").append(at.getX()).append(',').append(at.getY()).append(',').append(at.getZ())
          .append(" rch").append(inRange)
          .append(" y[").append(lo >= 0 ? "+" : "").append(lo)
          .append("..").append(hi >= 0 ? "+" : "").append(hi).append("] ");
        for (int i = 0; i < span; i++) {
            if (i > 0) sb.append(',');
            sb.append(per[i]);
        }
        return sb.toString();
    }

    /**
     * A break that did not come from watching a block turn to air: a named break the
     * position breaker sent ({@code named}), or a hit the server credited in chat (the
     * forager, {@code !named}). Same bookkeeping either way; {@code w} may be null when the
     * credit arrives between targets, in which case only the per-block figures are skipped.
     */
    protected void recordBreak(BlockPos w, boolean named) {
        if (mc.player == null || mc.level == null) return;
        notifications.recordBreak(nowMs());
        breakRate.record(BreakRateLimiter.tickOf(nowMs()));
        if (cfg.diagnostics.get() && w != null) diag.recordBreakAim(breakOffAxisDeg(w), named);
        stateMachine.onBlockBroke();
        if (w != null) {
            BlockPos feet = mc.player.blockPosition();
            diag.onBlockBroke(w.getX() - feet.getX(), w.getY() - feet.getY(), w.getZ() - feet.getZ());
        }
        selector.onGenuineBreak();

        aimWatchId = Long.MIN_VALUE;
        aimWatchTicks = 0;
        if (!named || (w != null && bpsWatchId == w.asLong())) {
            bpsWatchId = Long.MIN_VALUE;
            bpsWatchDoor = false;
            bpsWatchDoorId = null;
            stuckWatchTicks = 0;
        }
    }

    /** Runs every tick right after the scan and before the state machine. The forager's seam. */
    protected void afterScan() { }

    /** The state the machine is in this tick. */
    protected MinerState minerState() {
        return stateMachine.state();
    }

    /** The block the machine is aiming at in MINING, else null. */
    protected BlockPos aimedBlock() {
        return stateMachine.targetBlock();
    }

    /** Ticks a held, unbroken block may sit under the crosshair before it is excluded as stuck. */
    protected int stuckBreakTicks() {
        return STUCK_BREAK_TICKS;
    }

    /**
     * Ticks without a break before the machine treats the body as stranded and escapes.
     * The miner's break cadence is seconds; a forager credited by chat may legitimately go
     * a whole approach without one.
     */
    protected int dryBreakTicks() {
        return WalkFutilityPolicy.DRY_TICKS;
    }

    /**
     * Whether a watched block turning to air counts as a break. True on a mine. False where
     * the server credits hits some other way and restores the block — counting the client's
     * own air prediction there would count every hit twice.
     */
    protected boolean breakByAir() {
        return true;
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        head.applyFrame();
        renderer.render(event, stateMachine.targetBlock(), stateMachine.nextTarget());
    }
}
