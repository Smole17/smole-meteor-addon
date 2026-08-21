package ru.smole.addon.feature;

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
import ru.smole.addon.feature.superminer.BlockReachPolicy;
import ru.smole.addon.feature.superminer.BreakAimConePolicy;
import ru.smole.addon.feature.superminer.BreakRateLimiter;
import ru.smole.addon.feature.superminer.CursorGrabPolicy;
import ru.smole.addon.feature.superminer.ListMode;
import ru.smole.addon.feature.superminer.MinerState;
import ru.smole.addon.feature.superminer.RelocationWatch;
import ru.smole.addon.feature.superminer.failsafe.FailsafeCommandRunner;
import ru.smole.addon.feature.superminer.failsafe.FailsafeReaction;
import ru.smole.addon.feature.superminer.failsafe.FailsafeType;
import ru.smole.addon.feature.superminer.failsafe.ReactionOverride;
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

    // =========================================================================
    // Constants
    //
    // Only what the module itself still uses. Every other tuning constant moved
    // with the logic that reads it — the rotation humanisation to HeadDriver, the
    // descent thresholds to DescentGovernor, the pathfinder bounds to PathPilot,
    // the break cadence to BreakDriver, the render palette to MinerRenderer.
    // =========================================================================

    // Unbreakable-block escape: a wanted block that sits under the crosshair while
    // the attack key is held for this many consecutive ticks WITHOUT breaking is
    // treated as un-mineable-in-practice (server-protected / occluding / wrong
    // tool) and excluded for a TTL so the sweep moves on to breakable blocks
    // instead of freezing on it at 0 BPS — a public-server tell. 20 ticks (~1s)
    // clears any normal fast block first. The trigger is the MAX of this floor and
    // STUCK_BREAK_SLACK * the block's own expected break time, so a legitimately
    // slow-but-breakable block (buffed hardness / suboptimal tool) is never cut
    // off mid-break and stranded.
    private static final int STUCK_BREAK_TICKS = 20;
    private static final int STUCK_BREAK_SLACK = 2;

    // Failsafe thresholds. Which detectors are armed is still a setting; how
    // sensitive each one is is not.
    private static final float FS_ROTATION_DEG = 10f;
    private static final long FS_ROTATION_ECHO_MS = 1000L;
    // Two bars for a same-world teleport. The operator's mine resets by lifting the
    // player 10-60 blocks, in the same world, every cycle — which is why this check
    // used to ship off. 100 clears the reset with margin; a destination outside the
    // mining area is something the reset never produces, so it counts at 10.
    private static final double FS_TELEPORT_BLOCKS = 100.0;
    private static final double FS_TELEPORT_ESCAPE_BLOCKS = 10.0;
    private static final double FS_PLAYER_RADIUS = 4.0;
    private static final int FS_PLAYER_HOLD_MS = 6000;
    private static final int FS_CONFIRM_MS = 500;
    private static final int FS_REACT_DELAY_MS = 2000;
    private static final int FS_REACT_DELAY_RANDOM_MS = 1500;
    private static final int FS_PAUSE_SECONDS = 30;
    // Three interventions in a quarter of an hour is not a warp pad somebody walked
    // past; it is a person working on this client, and answering that with a fourth
    // identical 30-second pause is the tell.
    private static final int FS_ESCALATE_TRIPS = 3;
    private static final long FS_ESCALATE_WINDOW_MS = 900_000L;
    // Three matches in five minutes is not staff typing at you, it is a plugin
    // broadcast that happens to contain your name.
    private static final int FS_CHAT_NOISE_TRIPS = 3;
    private static final long FS_CHAT_NOISE_WINDOW_MS = 300_000L;
    // One full commit window: a chat suspicion inside this many ms of the last one
    // that counted is the SAME burst (three lines typed in a few seconds), not a
    // separate occurrence — see ChatNoisePolicy.
    private static final long FS_CHAT_NOISE_SPACING_MS = FS_REACT_DELAY_MS + FS_REACT_DELAY_RANDOM_MS;

    // =========================================================================
    // Settings
    //
    // Every knob lives in MinerSettings, which is handed this module's own
    // Settings object so the groups, names and order it registers are the ones
    // saved configs are keyed on.
    // =========================================================================

    final MinerSettings cfg = new MinerSettings(settings);

    // =========================================================================
    // Runtime State
    // =========================================================================

    /** The hours budget and the end-of-session commands. Declared first among the
     *  runtime state because the notifier below is handed a lambda over it, and a field
     *  initialiser may not read a field declared later. @see SessionLimiter */
    final SessionLimiter sessionLimiter = new SessionLimiter(cfg);

    /** Where the mine is. Declared before the scanner because the scanner needs it
     *  at construction. */
    final MiningArea area = new MiningArea(cfg);
    final BlockScanner scanner = new BlockScanner(cfg, area);

    /** Depth cap, layer dwell and the descend decision. @see DescentGovernor */
    final DescentGovernor descent = new DescentGovernor(cfg, scanner,
        // `this.` is required: a simple-name forward reference in a field
        // initialiser is illegal even inside a lambda. The state machine is
        // declared below and is always constructed before the first tick.
        () -> this.stateMachine.state() == MinerState.MINING);

    /** Walk-target and stuck-block exclusion sets. Declared before the diagnostics,
     *  which report the stuck count. @see MinerExclusions */
    final MinerExclusions exclusions = new MinerExclusions();

    /** The per-second throughput/stall readout and its counters. @see MinerDiagnostics */
    final MinerDiagnostics diag = new MinerDiagnostics(cfg, descent, exclusions,
        () -> this.stateMachine.state());

    /** Auto-tool. Declared after diag because it takes it: the swap census is the only
     *  evidence that a mid-break swap was withheld rather than never wanted. */
    private final ToolSwapper tools = new ToolSwapper(cfg, diag);
    private long bpsWatchId = Long.MIN_VALUE; // block under the crosshair we're breaking (accurate BPS count)
    /**
     * How far the crosshair was from {@link #bpsWatchId} on the tick it was ARMED, for the
     * `brk` census.
     *
     * <p>Stashed rather than measured at detection, and the first version got this wrong. The
     * crosshair watch notices a break one tick AFTER vanilla makes it, by seeing the position
     * read air; at the 300 deg/s this head runs, one tick is 15 degrees, so measuring then
     * reported an angle the crosshair never had. It made a first window read `look13%` when
     * half those breaks were on the crosshair by definition. The angle vanilla actually broke
     * at is the one from the tick the block WAS the crosshair block — which is this.
     */
    private double bpsWatchOffAxis = 0;
    /** Whether the watched block is a breakthrough door rather than wanted mass. Read on
     *  the tick the break is DETECTED, written on the tick the watch is ARMED — the two
     *  are a tick apart, which is why this is a field and not a local. */
    private boolean bpsWatchDoor = false;
    /** The door's registry id, captured while the block still exists — by the tick the
     *  break is detected the position is air and a read there would name air. */
    private String bpsWatchDoorId = null;

    /** Whether to climb a layer, and which column to carve. @see AscentGovernor */
    final AscentGovernor ascent = new AscentGovernor(cfg, scanner, descent, diag,
        // Same shape as descent's own supplier, and the same reason: a simple-name
        // forward reference to the state machine in a field initialiser is illegal
        // even inside a lambda.
        //
        // Not "is the state MINING" but "is anything DRIVING the carve": the stranded escape
        // runs the same executor from IDLE, and gating on the state alone is what deadlocked
        // the climb against the very condition it exists to end. See StrandedEscapePolicy.
        () -> this.stateMachine.state() == MinerState.MINING
            || this.stateMachine.strandedEscaping());

    // --- Manual-mining observation (debug-observe-manual) ---
    private final ManualObserver manualObserver = new ManualObserver();

    /** Everything that moves the head. @see HeadDriver */
    final HeadDriver head = new HeadDriver(cfg, scanner, diag);
    // Reactive layer: watches for the things a grinding player would react to and
    // decides what to do about them. All of its judgement lives in the failsafe
    // package (pure + unit-tested); this field is the only handle the module keeps.
    // volatile: written on the client thread in onActivate, read on the netty
    // thread by the packet handler.
    private volatile SuperMinerFailsafe failsafeLayer;

    /** The operator's own answer to a trip, typed out one line a second. Held here
     *  rather than inside the failsafe layer because the layer is pure judgement and
     *  this is the module standing down, staying alive to finish typing, and only then
     *  switching off. @see FailsafeCommandRunner */
    private final FailsafeCommandRunner failsafeCommandRunner = new FailsafeCommandRunner(
        () -> cfg.failsafeCommands.get(),
        line -> CommandSink.send(line, "failsafe command"));

    // --- Notifications ---
    //
    // The module publishes facts; every judgement about what to do with them lives
    // in the notify package. See AlertDispatcher for why the rate limits are
    // per-kind and not one shared window.

    private final MinerNotifications notifications = new MinerNotifications(
        cfg, diag.blockedSinceBreak,
        now -> failsafeLayer != null && failsafeLayer.holdsControl(now),
        sessionLimiter::elapsedMs);

    /** The attack key. @see BreakDriver */
    final BreakDriver breaker = new BreakDriver(cfg, scanner);

    /** The routeless walker: octant steering, one-block climbs, key writes. @see Walker */
    final Walker walker = new Walker(cfg, head, diag);

    /** What to mine and where to walk. @see TargetSelector */
    final TargetSelector selector = new TargetSelector(cfg, scanner, descent, exclusions, head, diag, ascent);

    /** Getting the body to a block worth mining. @see PathPilot */
    final PathPilot path = new PathPilot(cfg, scanner, walker, head, diag);

    /** Consecutive held-crosshair ticks the watched block has not broken; feeds the
     *  unbreakable-block escape above. */
    private int stuckWatchTicks = 0;
    /** The target the module has COMMITTED to, and how long it has produced nothing. The watch
     *  above cannot see this case: it needs a crosshair block and a held key, and the park it
     *  misses has neither. See {@link AimStallPolicy}. */
    private long aimWatchId = Long.MIN_VALUE;
    private int aimWatchTicks = 0;

    /** "The server just moved me." @see RelocationWatch */
    private final RelocationWatch relocation = new RelocationWatch();
    /** Set by the watch as early in the tick as possible, acted on once the tick's
     *  stand-down gates have all passed. Kept as a field and not a local because
     *  those gates {@code return}, and a relocation that arrives while a screen is
     *  open is still a relocation when the screen closes. */
    private boolean relocated = false;

    /** Simple name of the last screen seen open, for the mouse-grab recovery to name in
     *  its log line. Null until one is seen; not cleared, because the screen that ungrabbed
     *  the cursor is by definition already closed by the time the recovery notices. */
    private String lastScreenName = null;

    /** The second aperture: breaking the block the pass CHOSE, by naming it, instead of
     *  waiting for the crosshair to glide onto it. @see PositionBreaker */
    /**
     * Every block this module breaks, by either aperture, against the server's own limit.
     * {@code AntiNuker} counts {@code BlockBreakEvent} and does not care which packet caused
     * it, so both paths report here. See {@link BreakRateLimiter}.
     */
    final BreakRateLimiter breakRate = new BreakRateLimiter();

    final PositionBreaker positionBreaker =
        new PositionBreaker(cfg, scanner, exclusions, diag, breakRate, this::onPositionBreak);

    /** The IDLE/MINING/WALKING/RETURNING machine; see {@link MinerStateMachine}. */
    private final MinerStateMachine stateMachine = new MinerStateMachine(
        cfg, area, scanner, descent, ascent, selector, head, walker, breaker, path, diag,
        positionBreaker, breakRate);

    // =========================================================================
    // Constructor
    // =========================================================================

    public SuperMiner() {
        super(SmoleAddon.CATEGORY, "super-miner", "Mines blocks with realistic head movement pattern like a real player.");
        // Deferred to the constructor because the fields are initialised in declaration order and
        // `descent` is built before `ascent` — the ascent reads the descent's brakes, so the
        // dependency only closes here.
        descent.bindAscent(ascent::ascendNow);
        // Same shape, same reason: the selector owns the walk target and its viability, and
        // it is constructed after the governor that reads them. @see DigDownPolicy#walkMassHolds
        descent.bindWalkHold(selector::walkMassHoldsFloor);
        // The head driver needs to know what the mining state machine is doing, and
        // the state machine needs the head driver. Pushing a small read-only view
        // here keeps the compile-time dependency running one way.
        head.setPace(new HeadDriver.Pace() {
            @Override public MinerState state() { return stateMachine.state(); }
            @Override public float sweepStepSpeed() { return stateMachine.sweepStepSpeed(); }
        });
        // Same reason: the pilot needs the selector (to write off an unreachable
        // cluster) and needs to know whether we are WALKING (the direct-reposition
        // fast path is a WALKING-only move — the RETURNING target is a raw stand
        // position, not a block to find a spot for).
        path.wire(selector, () -> stateMachine.state() == MinerState.WALKING);
    }

    // =========================================================================
    // Custom Widget
    // =========================================================================

    /**
     * The session budget, and the one control that could not be a setting.
     *
     * <p>Rendered by Meteor's ModuleScreen between the setting groups and the keybind.
     * A button rather than a knob because resetting is an event, not a value: the budget
     * deliberately survives every toggle (see {@link ru.smole.addon.feature.superminer.SessionLimitPolicy}),
     * so without this the only way to hand back a session spent on reconnect loops was to
     * wait it out or edit the config file.
     *
     * <p>The label is a snapshot taken when the screen opens — Meteor builds this widget
     * once and never ticks it — so the button rewrites it after firing. That refresh is
     * the press's only feedback, which is why it is not optional.
     */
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

    /** Matches the "Session" row the Discord status embed prints, so the two readouts of
     *  the same number never look like two different numbers. */
    private String sessionBudgetLabel() {
        double hours = sessionLimiter.elapsedMs(nowMs()) / 3_600_000.0;
        double limit = cfg.sessionLimitHours.get();
        return limit > 0
            ? String.format(Locale.ROOT, "Session: %.1f/%.1f h", hours, limit)
            : String.format(Locale.ROOT, "Session: %.1f h (no limit)", hours);
    }

    // =========================================================================
    // Info String
    // =========================================================================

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

    // =========================================================================
    // Lifecycle
    // =========================================================================

    @Override
    public void onActivate() {
        stateMachine.reset();
        scanner.reset();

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
                // The mine reset lifts the player 10-60 blocks straight up, in the
                // same world, every cycle — vertical displacement IS the reset's
                // signature, not a staff /tp. MiningArea.contains tests all three
                // axes, so handing it the real Y would read every reset as "left
                // the area" and make TeleportScopePolicy hand back the 10-block
                // escape bar instead of the 100-block in-area one — tripping the
                // failsafe on the reset itself. Substituting the area's own
                // vertical midpoint (always inside the box, by construction) makes
                // this test deliberately horizontal: X and Z decide "inside my
                // mine", Y never can. A staff /tp that matters moves you sideways.
                // Do not "fix" this back into a 3D test.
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
        // Last, so the line reports the config the freshly-reset runtime is about
        // to run under rather than whatever the previous session left behind.
        diag.logConfig();
    }

    @Override
    public void onDeactivate() {
        // No cancel() here any more: the screenshot source belongs to SmoleBot now,
        // which keeps ticking it for as long as the bot stays enabled — including
        // through this module's own deactivation — so a capture queued just before
        // a kick still resolves normally instead of needing to be forced to text.
        //
        // That holds through a disconnect only because SmoleBot sets runInMainMenu in
        // its constructor. Meteor's Modules.onGameLeft deactivates every active module
        // that has not set that flag, so without it a kick would stop both modules in
        // the same pass and SmoleBot would tear the source down a moment after this
        // method queued the SESSION_END capture into it. If that flag ever goes, this
        // guarantee goes with it and the cancel() belongs back here.
        sessionLimiter.onDeactivate(nowMs());
        notifications.endSession(nowMs());

        stateMachine.shutdown();
        positionBreaker.shutdown();
        scanner.blocks.clear();
        scanner.blockSet.clear();
        head.restoreOnDeactivate();
        if (failsafeLayer != null) failsafeLayer.reset();
        failsafeCommandRunner.onDeactivate();

        path.shutdown();
        walker.releaseAllKeys();
    }

    // =========================================================================
    // Main Tick
    // =========================================================================

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        // Each tick re-decides whether the frame handler may move the head; the
        // states that want rotation set it back to true below. This MUST precede
        // the early-return guards: a tick that short-circuits (no player, creative,
        // pickaxe unequipped) has to release the camera, otherwise the render
        // frame keeps pinning it to the last target from the previous mining tick.
        head.driveRotation = false;

        long notifyNow = nowMs();

        if (mc.player == null || mc.level == null) return;

        // Polled here, before every gate below that can return: the watch measures
        // against the previous tick's position, so skipping ticks would let the
        // anchor go stale and read an ordinary walk as a teleport later. Acting on
        // it waits until those gates have passed — see onRelocated.
        //
        // The world goes in with the position because a warp to another world can land
        // on the same coordinates, and no distance rule can see that. It is the client's
        // own world key, so it catches a same-server warp, a Multiverse hop and a nether
        // portal alike — none of which send the login handshake GameJoinedEvent needs.
        if (relocation.poll(mc.level.dimension().identifier().toString(),
                mc.player.getX(), mc.player.getY(), mc.player.getZ())) relocated = true;

        notifications.recordPosition(mc.player.getX(), mc.player.getY(), mc.player.getZ());
        notifications.poll(notifyNow);

        // The client's mouse grab (see CursorGrabPolicy). ONE instruction in the whole
        // client writes cursorLocked = false — the unlockCursor() inside setScreen(nonNull) —
        // and the close that should grab it back is refused outright while the window is
        // unfocused, which an unattended session always is. Nothing retries: regaining focus
        // writes one field, and the only remaining re-lock path is a PHYSICAL mouse click.
        // So one screen is enough to make handleBlockBreaking refuse for the rest of the
        // session while rotation, walking, failsafes and alerts all keep working.
        //
        // Ahead of sampleLatch() on purpose: lockCursor() stamps attackCooldown = 10000 as
        // its second-to-last act, and the sample below is what turns that into ONE released
        // tick instead of a tick spent holding the key into a fresh latch (which, holding
        // `breaking` true, would skip vanilla's only reset and cost another). Observation
        // mode is exempt for the same reason it controls nothing else.
        boolean screenOpen = mc.gui.screen() != null || mc.gui.overlay() != null;
        // Which screen it was is the one thing the census cannot say — the module stands
        // down while a screen is up, so the open/close is invisible in `blk` — and it is
        // the whole question, because the answer picks the culprit: a ReconfiguringScreen
        // means the server moved us between worlds, an InventoryScreen means our own
        // notify capture (screenshot-inventory), anything else means a server menu.
        // Carrying the name to the recovery costs one field.
        if (mc.gui.screen() != null) lastScreenName = mc.gui.screen().getClass().getSimpleName();
        if (!cfg.debugObserveManual.get()
            && CursorGrabPolicy.mustRegrab(screenOpen, mc.mouseHandler != null && mc.mouseHandler.isMouseGrabbed())) {
            diag.cursorGrabs++;
            if (CursorGrab.force(mc)) {
                // INFO, not debug: a MC client does not print debug, and this is a rare,
                // discrete event whose absence from the log is itself the diagnosis.
                SmoleAddon.LOG.info("[SuperMiner] cursor was ungrabbed with no screen open"
                        + " — grab forced back (last screen: {}, window focused: {})",
                    lastScreenName == null ? "none seen this activation" : lastScreenName,
                    mc.isWindowActive());
            }
        }

        // Vanilla attack-cooldown latch (see AttackLatchPolicy). Sampled once per
        // tick, before any path that can press the attack key, because EVERY press
        // site has to honour it: a key held on the first tick after a screen closes
        // leaves vanilla's 10000-tick stamp uncleared and kills block breaking for
        // ~500 s while the sweep keeps gliding the head across the face.
        breaker.sampleLatch();
        if (breaker.attackLatched && stateMachine.state() == MinerState.MINING && cfg.diagnostics.get()) diag.latchTicks++;

        // Observation mode: watch the player mine by hand, control nothing.
        if (cfg.debugObserveManual.get()) { manualObserver.tick(); return; }

        // The reactive layer runs BEFORE any decision, and before the screen gate
        // below: it has to keep its "where were we a tick ago" snapshot fresh even
        // while we are standing down, or the first tick after a GUI closes compares
        // against minutes-old state. A staff member can also rotate you while you
        // have a menu open, which is exactly when it must still be watching.
        long failsafeNow = nowMs();
        // Sampled BEFORE failsafeLayer.tick() below, which can itself commit and set
        // resumeAtMs: read after that call, holdsControl would read true for even the
        // very first trip of an episode. Read here it means "was there already an open
        // episode walking into this tick", which is what tells a repeat commit under a
        // sustained trigger (a player standing nearby) from the trip that opens a fresh
        // one — see FailsafeCommandRunner's class doc.
        boolean failsafeHeldControlBeforeTick = failsafeLayer != null && failsafeLayer.holdsControl(failsafeNow);
        FailsafeType tripped = failsafeLayer == null ? null
            : failsafeLayer.tick(failsafeConfig(), failsafeNow);
        diag.failsafeToken = failsafeLayer == null ? "off" : failsafeLayer.diagToken(failsafeNow);
        String cmdToken = failsafeCommandRunner.diagToken();
        if (!cmdToken.isEmpty()) diag.failsafeToken += " " + cmdToken;
        // Ahead of the tripped/disabling block below: toggle() there runs
        // onDeactivate() synchronously, which calls failsafeLayer.reset() and clears
        // chatDisarmed along with everything else. A commit that escalates to
        // Disable on the very same tick the chat valve closed must not lose the
        // report of that closure to the reset that follows it.
        if (failsafeLayer != null && failsafeLayer.pollChatDisarmed()) {
            ChatUtils.warning("SuperMiner: chat failsafe disarmed — too many matches. Narrow failsafe-chat-keywords.");
            notifications.chatTriggerDisarmed(failsafeNow);
        }
        if (tripped != null) {
            // cfg.failsafe.get() is not re-tested here: SuperMinerFailsafe.tick returns
            // null outright when the layer is switched off, so a non-null trip already
            // implies it.
            boolean disabling = failsafeLayer.effectiveReaction() == FailsafeReaction.Disable;
            notifications.failsafeTripped(tripped, failsafeLayer.effectiveReaction(), disabling, failsafeNow);
            // After the alert, never before: the alert is what reaches the operator, and
            // a command list must not delay it.
            failsafeCommandRunner.onCommit(failsafeLayer.effectiveReaction(), failsafeNow,
                failsafeHeldControlBeforeTick);
        }
        // Ahead of the holdsControl gate below, which returns during a Pause and would
        // leave the list frozen mid-way. Nothing mines while it drains, whatever the
        // reaction: a list longer than the pause window waits for the list rather than
        // being cut off by the pause lifting.
        switch (failsafeCommandRunner.tick(failsafeNow)) {
            case IDLE -> { }
            case RUNNING -> {
                standDown();
                return;
            }
            case FINISHED -> {
                standDown();
                // toggle() runs onDeactivate() synchronously, which unsubscribes this
                // handler. The alert above wants a frame, so it is still only queued at
                // this point — but the capture is driven by SmoleBot's tick, not this
                // module's, and that keeps running regardless of SuperMiner's own state,
                // so the queued capture still resolves normally after we deactivate. This
                // is the one alert that most needs to arrive.
                toggle();
                return;
            }
        }
        if (failsafeLayer != null && failsafeLayer.holdsControl(failsafeNow)) {
            standDown();
            return;
        }

        // The hours budget. Placed after the failsafe on purpose: while a Pause holds
        // control somebody is standing over the player, and that is the one moment these
        // commands must not be typed — the shutdown waits for the pause to lift. Placed
        // before the screen gate for the mirror reason: the operator's own inventory must
        // not park the module in a shutdown that never completes.
        switch (sessionLimiter.tick(failsafeNow)) {
            case RUNNING -> { }
            case SHUTTING_DOWN -> {
                standDown();
                return;
            }
            case FINISHED -> {
                standDown();
                notifications.noteSessionLimit(cfg.sessionLimitHours.get());
                // toggle() runs onDeactivate() synchronously, which posts the SESSION_END
                // alert carrying the reason noted above.
                toggle();
                return;
            }
        }

        // A screen is open. Vanilla cannot turn the head or hold a key here — the
        // mouse is ungrabbed and no input is fed in — so anything we emit during
        // this window is a state the client provably cannot produce. Stand down
        // entirely; head.driveRotation is already false, so the frame handler lets go too.
        if (mc.gui.screen() != null) {
            standDown();
            return;
        }

        if (mc.player.getAbilities().instabuild) return;
        // only-pickaxe is a GATE — it refuses to mine without one — and auto-tool is a
        // CHOICE. Asking both leaves the miner idle whenever the fastest tool for the block
        // is not something named "pickaxe", so auto-tool supersedes it; the setting hides
        // itself to match.
        if (!cfg.autoTool.get() && cfg.onlyPickaxe.get() && !isHoldingPickaxe()) return;

        // Answered here and not where it is detected: everything it touches is
        // mining state, and there is no point re-deciding it on a tick that is
        // standing down anyway. It runs BEFORE the break watch below, which is
        // keyed to a block the crosshair was on in the old location.
        if (relocated) {
            relocated = false;
            onRelocated();
        }

        // The scanner drops whatever the world has invalidated since last tick and
        // reports the block that finished breaking, if one did.
        BlockPos justBroke = scanner.invalidateStale();

        // Auto-tool, decided here: after the scan is fresh, before anything presses the
        // attack key, and — inside ToolSwapPolicy — only ever between breaks. Asked of the
        // crosshair block, which is what vanilla is actually breaking; the sweep endpoint
        // is only a fallback for a crosshair resting on nothing.
        BlockPos underCrosshair = scanner.getCrosshairBlock();
        tools.tick(underCrosshair != null ? underCrosshair : stateMachine.targetBlock());
        // A break may have opened terrain along the active walk route.
        if (justBroke != null) path.onBlockBrokeNear(justBroke);

        // Accurate break detection (always on): watch the block under the
        // CROSSHAIR (what vanilla actually breaks) rather than the sweep's far
        // endpoint. Sweep breaks EVERY block the crosshair crosses on its way to
        // the endpoint, but the endpoint-only watch above counted at most one per
        // pass — grossly undercounting Sweep BPS. A break = the block we saw under
        // the crosshair last tick (while attacking a wanted block) is now air. Used
        // for the diag BPS AND to reset the mining-stall watchdog (a real break
        // means we are not wedged).
        boolean brokeThisTick = false;
        if (bpsWatchId != Long.MIN_VALUE) {
            BlockPos w = BlockPos.of(bpsWatchId);
            if (mc.level.getBlockState(w).isAir()) {
                brokeThisTick = true;
                notifications.recordBreak(nowMs());
                breakRate.record(BreakRateLimiter.tickOf(nowMs()));
                if (cfg.diagnostics.get()) diag.recordBreakAim(bpsWatchOffAxis, false);
                stateMachine.onBlockBroke();
                // Mining is demonstrably working: whatever gated the sweep before
                // now is history, and carrying it into the next stall's alert would
                // blame the wrong gate.
                BlockPos feet = mc.player.blockPosition();
                diag.onBlockBroke(w.getX() - feet.getX(), w.getY() - feet.getY(),
                                  w.getZ() - feet.getZ());
                // A door spends budget and never refills it; wanted mass refills it.
                // This is the entire cap — see BreakthroughPolicy.
                if (bpsWatchDoor) selector.onDoorBroke(); else selector.onGenuineBreak();
                if (cfg.diagnostics.get() && bpsWatchDoor) {
                    // bpsWatchDoorId, not a live block-state read: by this line the
                    // position is air and a read here would name minecraft:air. The id
                    // is captured on the ARMING side below, a tick earlier.
                    diag.onDoorBroke(bpsWatchDoorId, w.getX() - feet.getX(),
                                     w.getY() - feet.getY(), w.getZ() - feet.getZ());
                }
            }
        }
        BlockPos crossNow = scanner.getCrosshairBlock();
        boolean attacking = mc.options != null && mc.options.keyAttack.isDown();
        // Second way a held key breaks nothing: vanilla breaks mc.crosshairTarget,
        // which is an ENTITY hit whenever a mob/player/armour stand sits between the
        // eye and the block — handleBlockBreaking then cancels the break outright.
        // scanner.getCrosshairBlock() above is a world-only raycast and cannot see that, so
        // count the disagreement rather than guess about it later.
        if (cfg.diagnostics.get() && attacking && stateMachine.state() == MinerState.MINING
                && (mc.hitResult == null
                    || mc.hitResult.getType() != HitResult.Type.BLOCK)) {
            diag.noBlockTargetTicks++;
        }
        // The breakthrough door has to be watched too. This watch is what DETECTS the
        // break, and a door is by definition not wantedAt — without it the budget never
        // decrements and the three-block cap does not exist. It also hands the door to
        // the stuck watchdog below, which is what makes a server-protected door
        // self-excluding rather than a permanent freeze. committedDoor() reads the
        // selector's memo and never fills it, so this costs nothing on an ordinary tick.
        boolean crossIsDoor = crossNow != null && crossNow.equals(selector.committedDoor());
        long newWatchId = (attacking && crossNow != null
                && (scanner.wantedAt(crossNow) || crossIsDoor))
            ? crossNow.asLong() : Long.MIN_VALUE;
        boolean newWatchDoor = newWatchId != Long.MIN_VALUE && crossIsDoor
            && !scanner.wantedAt(crossNow);
        String newWatchDoorId = newWatchDoor
            ? BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(crossNow).getBlock()).toString()
            : null;

        // Unbreakable-block escape: while the SAME wanted block sits under the
        // held crosshair and keeps not breaking, count ticks; once the freeze
        // outlasts the block's OWN expected break time it is un-mineable in
        // practice (server-protected / occluding / wrong tool) — exclude it so the
        // selectors skip it and the sweep moves to breakable blocks instead of
        // freezing at 0 BPS. A real break (or the crosshair moving to another
        // block) resets the counter, so this only fires on a genuine
        // parked-and-stuck head, never on the fast glide across a live face. Two
        // guards keep it from stranding legitimate work: (1) the threshold scales
        // with the block's expected break time, so a slow-but-breakable block is
        // never cut off mid-break; (2) a below-feet block is NEVER excluded — that
        // is the floor we descend into (mirror of the stall watchdog's guard),
        // excluding it would strand the dig-down.
        if (newWatchId != Long.MIN_VALUE && newWatchId == bpsWatchId && !brokeThisTick) {
            BlockPos wp = BlockPos.of(newWatchId);
            boolean belowFeet = wp.getY() < mc.player.blockPosition().getY();
            int stuckLimit = Math.max(STUCK_BREAK_TICKS, scanner.evalAt(mc.player.blockPosition(), wp).breakTicks * STUCK_BREAK_SLACK);
            if (++stuckWatchTicks >= stuckLimit && !belowFeet) {
                exclusions.excludeStuck(newWatchId);
                stuckWatchTicks = 0;
                stateMachine.onBlockExcluded();
                if (cfg.diagnostics.get()) diag.stuckExcluded++;
            }
        } else {
            stuckWatchTicks = 0;
        }
        // The other half of the same watchdog, and the half the crosshair one structurally
        // cannot cover. It is keyed on `attacking && crossNow != null`, and both fail together
        // exactly when they are needed: with the crosshair off the block, BreakDriver refuses
        // to hold the key, so there is no attack and no crosshair block and the count stays at
        // zero -- `stuck 0/0` in all 1622 windows of the session that produced the ten-second
        // park. So watch what the module COMMITTED to instead, and let a break anywhere be the
        // only thing that clears it: a pass endpoint held across a productive glide never
        // accumulates. Same below-feet guard as above -- that is the floor we descend into.
        BlockPos aimed = stateMachine.state() == MinerState.MINING ? stateMachine.targetBlock() : null;
        long newAimId = aimed != null ? aimed.asLong() : Long.MIN_VALUE;
        if (newAimId != Long.MIN_VALUE && newAimId == aimWatchId && !brokeThisTick) {
            boolean aimBelowFeet = aimed.getY() < mc.player.blockPosition().getY();
            int aimLimit = AimStallPolicy.limit(scanner.evalAt(mc.player.blockPosition(), aimed).breakTicks);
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

        if (newWatchId != bpsWatchId && newWatchId != Long.MIN_VALUE && cfg.diagnostics.get()) {
            bpsWatchOffAxis = breakOffAxisDeg(BlockPos.of(newWatchId));
        }
        bpsWatchId = newWatchId;
        bpsWatchDoor = newWatchDoor;
        bpsWatchDoorId = newWatchDoorId;

        selector.startTick();
        diag.startTick();
        descent.tick();

        scanner.tickScan();
        // Sampled HERE, before the state machine: cand~ divides by mining ticks, so on a
        // window that never mined it reads 0.0 whether the scan set was empty or full.
        // See MinerDiagnostics#scanSizeMax.
        if (cfg.diagnostics.get()) diag.sampleScan(scanner.blocks.size());

        // After the scan, not before it. tick() primes the carve (it calls carve() itself so
        // every consumer on the tick reads one stable word), and the carve classifies its
        // cells against the scan set — so priming ahead of tickScan decided this tick's
        // commitment from the PREVIOUS tick's set. Nothing between the two reads the ascent,
        // so the move costs nothing.
        ascent.tick();

        exclusions.tick();

        // Sample the descent trigger's own inputs before the state machine acts on them.
        // `u` is what descendNow tests; `lvl` is the wide question it deliberately does not
        // ask. Kept as an OBSERVATION on purpose -- see DescentGovernor#upperReachableCount.
        if (cfg.diagnostics.get() && mc.player != null) {
            diag.descUpper = descent.upperReachableCount();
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

    static long nowMs() {
        return MinerClock.nowMs();
    }

    // =========================================================================
    // Gates and glue
    // =========================================================================

    /**
     * The server relocated us — on the operator's mine, the reset lifting the player
     * onto the roof of a freshly regenerated mine.
     *
     * <p>Free-Sweep had no such event, and the cost of not having one was the
     * reported "thinks for a couple of seconds after a reset, then starts digging".
     * Nothing was broken; everything was simply still describing where the body used
     * to be, and each belief expired on its own timer instead of on the move:
     *
     * <ul>
     *   <li>the scan set, centred on the old position, so nothing read as reachable
     *       and the machine sat in IDLE with the camera released (that is the "stands
     *       still, head does not move" half of the report) — now invalidated by
     *       distance in {@code BlockScanner.tickScan};
     *   <li>the layer dwell, whose hard gap the teleport's own change of feet Y had
     *       just armed, refusing the floor — which on a mine roof is the only mass
     *       there is (see {@code DescentGovernor.onRelocated});
     *   <li>the sweep latches, the walk target and the route search
     *       ({@code MinerStateMachine.onRelocated});
     *   <li>the exclusion sets, scored against a mine that no longer exists: after a
     *       regeneration a block that would not break before is simply a new block;
     *   <li>the committed aim reference, which {@code AimReferencePolicy} tests
     *       horizontally and so cannot notice a purely vertical lift at all.
     * </ul>
     */
    private void onRelocated() {
        stateMachine.onRelocated();
        descent.onRelocated(mc.player.blockPosition().getY());
        ascent.onRelocated();
        exclusions.reset();
        selector.reset();
        head.aimRefValid = false;
        // The scan set is what every decision later in this tick reads, so refresh it
        // here rather than leaving it to tickScan's own move trigger further down:
        // both would fire, and doing it now keeps the ordering obvious.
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

    /** Let go of everything the server can see: keys, the path executor's keys, and
     *  — because {@code head.driveRotation} is left false by the caller — the camera.
     *  Every gate that means "the module must not be visible on the wire right now"
     *  goes through here. */
    private void standDown() {
        walker.releaseAllKeys();
        if (path.pathExecutor != null) path.pathExecutor.releaseAllKeys();
    }

    /** Resolve the failsafe settings for this tick. */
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

    /** Resolve each detector's pinned reaction, once per tick.
     *
     *  <p>Resolution happens HERE, at the settings, and not inside the failsafe
     *  layer: {@link ReactionOverride#Default} is a question about configuration and
     *  the layer must only ever be handed reactions it can act on. Everything
     *  downstream — the commit, the escalation ledger, the command runner — keeps
     *  speaking the three-valued {@link FailsafeReaction} it always did.
     *
     *  <p>An {@link EnumMap} per tick rather than a cached one: these are settings
     *  the operator can change mid-session from Meteor's GUI, and a map built once
     *  would go stale the moment they did. Seven entries at 20 Hz costs nothing next
     *  to the {@code Config} record already being rebuilt around it. */
    private Map<FailsafeType, FailsafeReaction> failsafeReactions() {
        FailsafeReaction fallback = cfg.failsafeReaction.get();
        EnumMap<FailsafeType, FailsafeReaction> m = new EnumMap<>(FailsafeType.class);
        m.put(FailsafeType.FORCED_ROTATION, cfg.failsafeRotationReaction.get().resolve(fallback));
        m.put(FailsafeType.TELEPORT, cfg.failsafeTeleportReaction.get().resolve(fallback));
        m.put(FailsafeType.PLAYER_NEARBY, cfg.failsafeProximityReaction.get().resolve(fallback));
        m.put(FailsafeType.WORLD_CHANGE, cfg.failsafeWorldChangeReaction.get().resolve(fallback));
        m.put(FailsafeType.SERVER_SCREEN, cfg.failsafeServerScreenReaction.get().resolve(fallback));
        m.put(FailsafeType.CHAT_MENTION, cfg.failsafeChatReaction.get().resolve(fallback));
        m.put(FailsafeType.MINING_FATIGUE, cfg.failsafeMiningFatigueReaction.get().resolve(fallback));
        return m;
    }

    /** The status rows. Public because the bot builds the same embed for a
     *  {@code /status} typed by hand. */
    public List<NotifyEvent.Field> statusFields() {
        return notifications.sessionFields(nowMs());
    }

    /** Netty thread. The layer only translates and queues here — reading the world
     *  or the player off the client thread is a data race. */
    @EventHandler
    private void onPacketReceive(PacketEvent.Receive event) {
        // Stamp only — the watch measures the displacement on the client thread,
        // where reading the player is legal. Deliberately independent of the
        // failsafe below: the invalidation this drives has to happen whether or not
        // the operator has any failsafe detector switched on.
        if (event.packet instanceof ClientboundPlayerPositionPacket) relocation.onServerPosition();

        SuperMinerFailsafe f = failsafeLayer;
        if (f != null) f.onPacket(event.packet);
    }

    /** Netty thread, like {@link #onPacketReceive}: the mixin posts this at the HEAD
     *  of {@code onOpenScreen}, before the packet is handed to the main thread. The
     *  layer only stamps a field here. MinerClock is nanoTime-based and safe to call
     *  from any thread. */
    @EventHandler
    private void onInventoryOpen(InventoryOpenEvent event) {
        SuperMinerFailsafe f = failsafeLayer;
        if (f != null) f.onServerScreen(MinerClock.nowMs());
    }

    /** A world arrived while we were mining in another one: a warp, a dimension
     *  change, a server move. */
    @EventHandler
    private void onGameJoined(GameJoinedEvent event) {
        if (failsafeLayer != null) failsafeLayer.onWorldChange(failsafeConfig(), nowMs());
    }

    /** Client thread. Every line is remembered; only some are worth reporting, and
     *  fewer still are worth reacting to.
     *
     *  <p>The failsafe branch deliberately does NOT go through
     *  {@code notifications.onChatLine}: that method returns early unless the Discord
     *  bot is configured, and the failsafe must work on a client that has never been
     *  paired. */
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

    /** Main client thread, not netty: {@code ClientConnection} only stores the
     *  disconnect reason and closes the channel when {@code channelInactive} fires
     *  on netty, but {@code handleDisconnection()} — which actually invokes
     *  {@code onDisconnected} and triggers this event — runs from
     *  {@code ClientConnection.tick()}, driven by {@code MinecraftClient.tick()}.
     *  Still must not block here: the actual HTTP send is handed to a worker
     *  inside {@code MinerNotifications} precisely so this path never stalls the
     *  client, and the notifier's post is synchronised and safe to call from any
     *  thread regardless. No screenshot: by the time
     *  this fires the world is gone, and the reason string already carries what
     *  the operator needs — requesting a frame here would only risk a capture
     *  that can never complete. */
    @EventHandler
    private void onDisconnect(DisconnectEvent event) {
        notifications.onDisconnected(event.getReason(), nowMs());
    }

    /** The world went away. Nothing to capture any more, so release the camera state
     *  the same way a deactivate would. */
    @EventHandler
    private void onGameLeft(GameLeftEvent event) {
        notifications.onGameLeft();
    }

    // =========================================================================
    // Select-block bind
    //
    // Both handlers exist because Meteor routes a bound mouse button through
    // MouseClickEvent and a bound key through KeyEvent — a keybind set to, say,
    // mouse 4 never produces a KeyEvent at all. Neither event carries which key
    // fired in a form worth matching on, so the bind is asked directly whether
    // it is down, exactly as Nuker does.
    // =========================================================================

    @EventHandler
    private void onKey(KeyInputEvent event) {
        if (event.action == KeyAction.Press) addTargetedBlockToWhitelist();
    }

    @EventHandler
    private void onMouseClick(MouseClickEvent event) {
        if (event.action == KeyAction.Press) addTargetedBlockToWhitelist();
    }

    /** Toggles the block under the crosshair in the whitelist.
     *
     *  <p>Unlike Nuker's version this always edits the whitelist rather than
     *  whichever list {@code list-mode} selects — picking blocks by eye is a
     *  whitelist workflow. When the mode is Blacklist the edit still happens but
     *  is inert, so say so rather than let it look like it took effect; flipping
     *  the mode out from under the user on a keypress would be worse. */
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

    // =========================================================================
    // Render
    // =========================================================================


    private final MinerRenderer renderer = new MinerRenderer(cfg, scanner, path);

    /**
     * A block the POSITION path broke, reported the instant it came off.
     *
     * <p>Not the crosshair watch, and not shareable with it. That watch is a NEXT-TICK
     * observation — it remembers the block the crosshair rested on and checks whether it has
     * gone — because vanilla breaks somewhere inside its own tick and there is no other way
     * to notice. The named break has no such problem: {@code startDestroyBlock} destroys the
     * block inside its prediction, so the position is already air when the call returns and
     * the report is exact.
     *
     * <p>It carries the same four consequences the crosshair watch carries, minus the door
     * half — the position path never names a door, see {@code driveBreakGate}.
     *
     * <p>The disarm at the end is the one piece of coupling between the two. The crosshair
     * watch is armed at the head of this tick, before the named break runs, so a crosshair
     * resting on the block we go on to name would see air next tick and count the same block
     * a second time. That cannot happen while vanilla is able to break it — the policy stands
     * down on those ticks — but it can inside the post-break window, where the key stays down
     * and vanilla breaks nothing.
     */
    /**
     * How far the crosshair was from a block at the instant it came off, in degrees.
     *
     * <p>To the block CENTRE, not to the aim point the reach check validated: by the time this
     * runs the position is already air and that point no longer exists. The crosshair aperture
     * reports here too — its breaks land near zero by construction, which is what makes the
     * tail readable as the named aperture's own contribution.
     */
    private double breakOffAxisDeg(BlockPos pos) {
        if (mc.player == null) return 180.0;
        Vec3 eye = mc.player.getEyePosition();
        Vec3 view = mc.player.getViewVector(1.0f);
        return BreakAimConePolicy.offAxisDeg(view.x, view.y, view.z,
            pos.getX() + 0.5 - eye.x, pos.getY() + 0.5 - eye.y, pos.getZ() + 0.5 - eye.z);
    }

    /** Ticks between volume-profile samples. Once a second: it is a full pass over the scan
     *  set and it exists to describe a room, which does not change tick to tick. */
    private static final int VOL_SAMPLE_PERIOD = 20;
    private int volSampleTicks = 0;

    /**
     * A per-layer census of what is left, relative to the feet, with the reachable subset.
     *
     * <p>Answers the question every geometric argument this session lacked: not "how many
     * blocks" but "arranged how". Five carved layers under a wall of mass reads as five leading
     * zeroes; a pocket reads as zeroes on both sides of the body.
     */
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
        if (span > 48) return null;                 // absurd; do not print a wall of numbers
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
        // Absolute feet position. Nothing else in the census carries one -- every block is
        // printed as an offset -- and that is what made the 2026-08-20 reach report expensive
        // to chase: the seat named two world coordinates and the log could not be lined up
        // against them. A location snapshot without a location is half a snapshot.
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

    private void onPositionBreak(BlockPos w) {
        if (mc.player == null || mc.level == null) return;
        notifications.recordBreak(nowMs());
        breakRate.record(BreakRateLimiter.tickOf(nowMs()));
        if (cfg.diagnostics.get()) diag.recordBreakAim(breakOffAxisDeg(w), true);
        stateMachine.onBlockBroke();
        BlockPos feet = mc.player.blockPosition();
        diag.onBlockBroke(w.getX() - feet.getX(), w.getY() - feet.getY(), w.getZ() - feet.getZ());
        selector.onGenuineBreak();

        // A break is a break wherever it came from: the aim watch measures whether the module
        // is PRODUCING, so it clears outside the crosshair-watch branch below. This is the
        // named aperture's path and it never sets brokeThisTick, so without this line a
        // productive named run would still accumulate a stall on its own target.
        aimWatchId = Long.MIN_VALUE;
        aimWatchTicks = 0;
        if (bpsWatchId == w.asLong()) {
            bpsWatchId = Long.MIN_VALUE;
            bpsWatchDoor = false;
            bpsWatchDoorId = null;
            stuckWatchTicks = 0;
        }
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        head.applyFrame();
        renderer.render(event, stateMachine.targetBlock(), stateMachine.nextTarget());
    }
}
