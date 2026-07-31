package ru.smole.addon.feature;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;

import meteordevelopment.meteorclient.events.game.GameJoinedEvent;
import meteordevelopment.meteorclient.events.game.GameLeftEvent;
import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.BlockListSetting;
import meteordevelopment.meteorclient.settings.BlockPosSetting;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.ColorSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.network.MeteorExecutor;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.ShapeContext;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.world.BlockView;
import net.minecraft.world.RaycastContext;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.event.network.DisconnectEvent;
import ru.smole.addon.feature.superminer.AimReferencePolicy;
import ru.smole.addon.feature.superminer.AimSafety;
import ru.smole.addon.feature.superminer.AscentPolicy;
import ru.smole.addon.feature.superminer.BlockEval;
import ru.smole.addon.feature.superminer.BlockPriority;
import ru.smole.addon.feature.superminer.BlockPriorityPolicy;
import ru.smole.addon.feature.superminer.BreakAction;
import ru.smole.addon.feature.superminer.BreakCadenceController;
import ru.smole.addon.feature.superminer.BreakTier;
import ru.smole.addon.feature.superminer.BreakTiming;
import ru.smole.addon.feature.superminer.DescentDepthPolicy;
import ru.smole.addon.feature.superminer.DigDownPolicy;
import ru.smole.addon.feature.superminer.DirectRepositionPolicy;
import ru.smole.addon.feature.superminer.LayerDescentPolicy;
import ru.smole.addon.feature.superminer.ListMode;
import ru.smole.addon.feature.superminer.MineMode;
import ru.smole.addon.feature.superminer.MineVsWalkPolicy;
import ru.smole.addon.feature.superminer.EaseRotation;
import ru.smole.addon.feature.superminer.EvalInvalidation;
import ru.smole.addon.feature.superminer.FaceScatter;
import ru.smole.addon.feature.superminer.FrontDrillPolicy;
import ru.smole.addon.feature.superminer.RotationController;
import ru.smole.addon.feature.superminer.RotationJitter;
import ru.smole.addon.feature.superminer.RotationSlew;
import ru.smole.addon.feature.superminer.RotationSnapPolicy;
import ru.smole.addon.feature.superminer.SweepAimController;
import ru.smole.addon.feature.superminer.SweepPriorityFocus;
import ru.smole.addon.feature.superminer.WalkStarvationPolicy;
import ru.smole.addon.feature.superminer.WalkTargetExclusions;
import ru.smole.addon.feature.superminer.WalkTargetPolicy;
import ru.smole.addon.feature.superminer.failsafe.FailsafeReaction;
import ru.smole.addon.feature.superminer.failsafe.FailsafeType;
import ru.smole.addon.feature.superminer.failsafe.SuperMinerFailsafe;
import ru.smole.addon.feature.superminer.notify.ChatWatch;
import ru.smole.addon.feature.superminer.notify.HealthWatch;
import ru.smole.addon.feature.superminer.notify.NotifyEvent;
import ru.smole.addon.feature.superminer.notify.NotifyKind;
import ru.smole.addon.feature.superminer.notify.ScreenshotSource;
import ru.smole.addon.feature.superminer.notify.SessionStats;
import ru.smole.addon.feature.superminer.notify.Severity;
import ru.smole.addon.feature.superminer.notify.AlertDispatcher;
import ru.smole.addon.feature.superminer.notify.AlertNotifier;
import ru.smole.addon.feature.superminer.notify.NotifySettings;
import ru.smole.addon.mixin.IKeyBindingAccessor;
import ru.smole.addon.pathfinder.AStarPathfinder;
import ru.smole.addon.pathfinder.BlockStateAccessor;
import ru.smole.addon.pathfinder.MovementHelper;
import ru.smole.addon.pathfinder.ChunkSnapshot;
import ru.smole.addon.pathfinder.PathExecutor;
import ru.smole.addon.pathfinder.PathfindingService;
import ru.smole.addon.pathfinder.PathReuse;
import ru.smole.addon.pathfinder.WalkMath;
import ru.smole.addon.pathfinder.WorldPathAccess;
import ru.smole.addon.setting.BlockPriorityListSetting;

public class SuperMiner extends Module {

    // =========================================================================
    // State Machine
    // =========================================================================

    private enum MinerState {
        IDLE,       // No blocks to mine
        MINING,     // Actively breaking a target block
        WALKING,    // Moving to a block via pathfinder or simple movement
        RETURNING   // Walking back to mining area
    }

    // =========================================================================
    // Constants
    // =========================================================================

    private static final int SCAN_INTERVAL = 10;
    // Sweep target budget = expected break ticks + this margin (MightyMiner uses 40)
    private static final int SWEEP_FAILSAFE_TICKS = 40;
    /** Ticks a single tap "settles" before it may re-tap — matches vanilla's post-break cooldown. */
    private static final int TAP_SETTLE_TICKS = 5;
    /** Duration (ms) of the small-turn snap-through micro-hop. Fixed and NOT
     *  floored by max-turn-speed (see EaseRotation.buildSnap), so the crosshair
     *  lands within one tick (<50ms) and the break gate opens next tick. */
    private static final long SMALL_TURN_SNAP_MS = 40;
    /** Sweep mode: the pass endpoint counts as "reached" (repick a new far block)
     *  once the head is within this angle of it — about half a block at reach. */
    private static final float SWEEP_ENDPOINT_REACHED_DEG = 8f;
    private static final int EMPTY_CANDIDATE_GRACE = 3;
    private static final int STUCK_THRESHOLD = 40;
    private static final int MAX_PATH_FAILURES = 3;
    private static final int LAYER_STUCK_THRESHOLD = 60;
    private static final int WALK_EXCLUSION_TTL = 600; // 30s: retry failed walk targets later
    private static final int WALK_EXCLUSION_CLEAR_COOLDOWN = 100; // 5s: rate-limit the starvation safety-clear
    private static final int WALK_TARGET_CACHE_TICKS = 40; // 2s: cluster scoring is O(n * 125)
    private static final int LOCAL_MASS_MIN = 4; // reachable at-or-above blocks that justify sweeping in place
    // Sweep speed-first: consecutive MINING ticks the local face must stay thin
    // (mineBeatsWalk says "walk to a denser mass") before abandoning the
    // stragglers and moving on. A short grace so eating THROUGH a wall — a brief
    // dip in reachable count — does not flap MINING<->WALKING. ~0.25s.
    private static final int STRAGGLER_ABANDON_TICKS = 5;
    // Sweep anti-spin: the dense endpoint pick is bounded to +/- this yaw arc
    // around a per-episode FROZEN forward heading (sweepFaceYaw). Half-angle < 90
    // so no two in-cone endpoints can span 180° (which would let the head glide
    // "through the back"); >= ~77° so a close-range flat wall face (atan(4.4/1))
    // still fits entirely inside the cone and sweeps edge-to-edge.
    private static final float SWEEP_FORWARD_ARC_DEG = 80f;
    // Sweep front-drill: before the wide farthest-by-angle sweep glides PAST it,
    // clear the block directly in front of and below the body. That block has a
    // steep aim pitch (close + below the eye) and sits BELOW the hull the wide-yaw
    // glide lines span, so a plain sweep never crosses it — it "mines the far
    // blocks and leaves the one right in front". Front-drill only fires for a block
    // within this half-window of the FROZEN forward heading (dead ahead, not beside
    // — a near-but-beside block would win farthest-by-angle and pull the head off
    // the front column). A block subtends ~21° at the ~2.7-block near band.
    private static final float FRONT_DRILL_YAW_DEG = 18f;
    // ...and at least this far BELOW the current aim pitch (a block the head is
    // reaching OVER). Front-drill picks the NEAREST such block by eye distance
    // (nearest commits to one block and cannot ping-pong the way farthest-by-angle
    // would), latches it until it breaks, then resumes the parked far sweep.
    private static final float FRONT_DRILL_MIN_DROP_DEG = 8f;
    // Sweep stall watchdog: if the bot neither breaks a block nor advances for
    // this many ticks (~1.25s) it is wedged (creep mashing the body against a
    // non-mineable/occluding surface, crosshair pinned on a non-wanted block →
    // attack gated off → 0 BPS forever). Recover: stop creeping, exclude the
    // spot, walk elsewhere. STALL_MOVE_EPS_SQ = (0.2 block)^2 — below this net
    // move the body is not making forward progress.
    private static final int MINING_STALL_TICKS = 25;
    private static final double STALL_MOVE_EPS_SQ = 0.04;
    // Break-based stall watchdog: the movement watchdog above resets on ANY body
    // motion, so a head that keeps sliding (creep) while breaking NOTHING never
    // trips it ("moving but not mining" — e.g. a narrow corridor bored into an
    // occluded/empty pocket). Independently: this many consecutive MINING ticks
    // with ZERO breaks anywhere (regardless of motion) is a genuine 0-BPS wedge —
    // unstick the same way. Longer than the movement watchdog and any single
    // block's break time, so normal ~1-block/tick sweeping never trips it.
    private static final int NO_BREAK_STALL_TICKS = 30;
    // Sweep face re-seed: BEFORE the nuclear walk-away above, a shorter zero-break
    // stall usually means the FROZEN sweepFaceYaw went stale — the sweep+creep bored
    // the body-level corridor forward, so the frozen forward heading now points into
    // the dug-out pocket while the remaining mass has shifted to the side, and the
    // farthest-by-angle glide sweeps the crosshair across air / the non-wanted rim
    // (0 breaks). At this many zero-break ticks (~0.4s), re-seed the face from the
    // CURRENT candidate centroid + drop the endpoint so the aim re-anchors to where
    // the mass actually is — a cheap in-place re-aim that keeps MINING. Below the
    // movement/break watchdogs and above a legitimate small air-gap glide (a few
    // ticks), so healthy sweeping and short productive gap-crossings never trip it.
    private static final int NO_BREAK_RESEED_TICKS = 8;
    // Sweep "only crumbs → stop" guard: stop mining entirely only when FEWER than
    // this many mineable blocks remain within range*1.5 (direction-agnostic,
    // ignoring exclusions). Above it there is still a real mass to work — a floor
    // to dig straight down into, or an occluded/excluded pocket — so stopping
    // would strand legitimate descent.
    private static final int CRUMB_STOP_MIN = 8;

    // Sweep "layer done → descend" trigger (see LayerDescentPolicy). Once the
    // reachable at-or-above-feet blocks in range have thinned to at most
    // DESCEND_UPPER_THIN_MAX while at least DESCEND_FLOOR_SOLID_MIN mineable
    // blocks sit in the column underfoot, abandon the scattered crumbs of this
    // layer (the allowed <20% remnant) and dig straight down instead of trekking
    // across the layer picking them off one by one.
    private static final int DESCEND_UPPER_THIN_MAX = 3;
    private static final int DESCEND_FLOOR_SOLID_MIN = 5;
    // Layer ascent (see AscentPolicy /
    // docs/superpowers/specs/2026-07-28-superminer-layer-ascent-design.md): the
    // miner may hop ONE layer up onto an adjacent ledge, when a standable ledge
    // sits beside it and at least ASCENT_MIN_UPPER_MASS wanted blocks are at or
    // above that ledge in reach from it (and strictly more than from where it
    // stands now). This floor is an absolute "worth the hop at all" bar; the
    // comparison against the current spot is what protects throughput.
    private static final int ASCENT_MIN_UPPER_MASS = 8;
    // Ledge candidates are ranked by that mass; stop counting once a candidate is
    // comfortably past the threshold. Bounds the ranking pass over blocksToMine
    // (up to 8 candidates x the scan set) in the dense case, which is the only
    // case where the set is large.
    private static final int ASCENT_RANK_CAP = 32;
    // Ticks a committed hop may take before it is abandoned (~2s; a one-block step
    // over at most 1.5 blocks of ground).
    private static final int ASCENT_DEADLINE_TICKS = 40;
    // After a SUCCESSFUL climb: stops back-to-back staircase runs.
    private static final long ASCENT_COOLDOWN_MS = 4000L;
    // After a rejected roll / missing ledge / abandoned hop: stops per-tick
    // re-evaluation of the same fork.
    private static final long ASCENT_RETRY_MS = 1500L;
    // After LANDING on a ledge: descent is suppressed for this long. The two
    // metrics either side of the fork are not the same population — a ledge
    // qualifies on ASCENT_MIN_UPPER_MASS raw scan entries (no accessibility, no
    // LOS), while computeDescendNow counts only accessible + reachable ones — so
    // a mass with few exposed faces can pass the first test and still leave
    // descendNow() true on arrival, with the column under the ledge (starting
    // with the block just climbed onto) supplying the floor mass. Without this
    // window the bot digs straight back down through the block it just stepped
    // on: visible up-down repetition at one spot, the worst kind of tell. A
    // beat of working the new layer first is enough to break that.
    private static final long ASCENT_SETTLE_MS = 1500L;
    // Unbreakable-block escape: a wanted block that sits under the crosshair while
    // the attack key is held for this many consecutive ticks WITHOUT breaking is
    // treated as un-mineable-in-practice (server-protected / occluding / wrong
    // tool) and excluded for STUCK_BLOCK_TTL ticks so the sweep moves on to
    // breakable blocks instead of freezing on it at 0 BPS (a public-server tell).
    // 20 ticks (~1s) clears any normal fast block first; the TTL retries it later
    // so a genuinely-slow-but-only-option block is still ground down eventually.
    // The trigger is the MAX of this floor and STUCK_BREAK_SLACK * the block's own
    // expected break time, so a legitimately slow-but-breakable block (buffed
    // hardness / suboptimal tool) is never cut off mid-break and stranded.
    private static final int STUCK_BREAK_TICKS = 20;
    private static final int STUCK_BREAK_SLACK = 2;
    private static final int STUCK_BLOCK_TTL = 200; // ~10s
    // Sweep head "oval" humanizer: yaw and pitch oscillate at slightly different
    // (incommensurate) angular frequencies so the crosshair traces a slowly
    // precessing horizontal oval rather than a rigid ellipse or a flat line.
    private static final double WOBBLE_YAW_W = 7.4;   // rad/s (~0.85s period)
    private static final double WOBBLE_PITCH_W = 5.7; // rad/s (~1.1s period)
    // Past this squared horizontal displacement a WALKING excursion was a real
    // reposition, so the committed mining heading is stale and target selection
    // re-syncs to the live head. (1.5 blocks)^2. See AimReferencePolicy.
    private static final double AIM_REF_REPOSITION_DISTSQ = 2.25;
    // When the area is exhausted, rescan the range*3 cube at most this often
    // instead of every tick.
    private static final int EMPTY_SCAN_INTERVAL = 5;

    // Direct-reposition fast-path: when the stand spot is a flat step / single
    // block up-down and within this horizontal gate, walk straight there this
    // tick instead of the off-thread stand-spot search + A*. See
    // tryDirectReposition / DirectRepositionPolicy.
    private static final double DIRECT_REPOSITION_MAX = 3.0;
    private static final double DIRECT_REPOSITION_MAX_SQ =
        DIRECT_REPOSITION_MAX * DIRECT_REPOSITION_MAX;

    // =========================================================================
    // Settings
    // =========================================================================

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgHumanize = settings.createGroup("Humanize");
    private final SettingGroup sgArea = settings.createGroup("Mining Area");
    private final SettingGroup sgRotation = settings.createGroup("Rotation");
    private final SettingGroup sgPathfinder = settings.createGroup("Pathfinder");
    private final SettingGroup sgFilter = settings.createGroup("Block Filter");
    private final SettingGroup sgFailsafe = settings.createGroup("Failsafe");
    private final SettingGroup sgNotify = settings.createGroup("Notifications");
    private final SettingGroup sgRender = settings.createGroup("Render");

    // --- General ---

    private final Setting<MineMode> mineMode = sgGeneral.add(new EnumSetting.Builder<MineMode>()
        .name("mine-mode")
        .description("Adaptive = tap instant blocks, hold slow ones (human-like). Hold/Click = manual override. Sweep = max throughput: the head glides across the mass at a constant speed with LMB held, breaking blocks as the crosshair crosses them (like a human sweeping) instead of aiming at each block one at a time — much faster in dense areas, but the least human-like.")
        .defaultValue(MineMode.Adaptive)
        .build()
    );

    private final Setting<Double> sweepSpeed = sgRotation.add(new DoubleSetting.Builder()
        .name("sweep-speed")
        .description("Sweep mode only: constant head speed (degrees/second) gliding across the mass. Vanilla breaks at most one block PER TICK (20/s), so the goal is to advance ~one block per tick: too low re-mines the same block, too high skips blocks between ticks. Measured manual mining sweeps at ~450-550 deg/s for ~20 BPS. Tune up until BPS peaks, then back off. Not limited by max-turn-speed.")
        .defaultValue(500.0)
        .min(60).max(1200).sliderRange(120, 900)
        .visible(() -> mineMode.get() == MineMode.Sweep)
        .build()
    );

    private final Setting<Double> sweepWobble = sgRotation.add(new DoubleSetting.Builder()
        .name("sweep-wobble")
        .description("Sweep mode: overlay a small organic yaw+pitch oscillation on the head so the crosshair traces a slowly-drifting horizontal OVAL across the mass instead of a rigid horizontal line — looks far more human. Degrees of amplitude (pitch swings ~half as wide as yaw, and the two axes drift out of phase so the loop never repeats exactly). 0 = off. Keep it small (2-4) so the crosshair stays on the mined face.")
        .defaultValue(3.0)
        .min(0).max(10).sliderRange(0, 8)
        .visible(() -> mineMode.get() == MineMode.Sweep)
        .build()
    );

    private final Setting<Double> sweepJitter = sgRotation.add(new DoubleSetting.Builder()
        .name("sweep-jitter")
        .description("Sweep mode: overlay an APERIODIC random-walk jitter (hand tremor) on the head, on top of the oval wobble. The smooth glide and the sinusoidal wobble are perfectly regular — a bot tell; this term never repeats, so the crosshair path looks human. Degrees of max amplitude (pitch swings half as wide). Keep small (0.4-1.0) so the crosshair stays on the mined face. 0 = off.")
        .defaultValue(0.6)
        .min(0).max(4).sliderRange(0, 2)
        .visible(() -> mineMode.get() == MineMode.Sweep)
        .build()
    );

    private final Setting<Boolean> passageFirst = sgGeneral.add(new BoolSetting.Builder()
        .name("passage-first")
        .description("Layered mining order: clear the BODY-LEVEL blocks first (the feet + head 1x2 slot, the walkable passage) across the whole face, THEN the blocks above head — the human way that keeps a corridor you can walk through, instead of shaving the face top-first. Never digs below the feet (no fall risk), and does not narrow the sweep (same ~20 BPS, just reordered vertically). No effect where nothing sits above head height (e.g. a 2-tall layer).")
        .defaultValue(true)
        .visible(() -> mineMode.get() == MineMode.Sweep)
        .build()
    );

    private final Setting<Boolean> frontFirst = sgGeneral.add(new BoolSetting.Builder()
        .name("front-first")
        .description("Sweep mode: before reaching PAST it, first clear the block directly in front of and below the body — the near, low block the wide sweep glides over and leaves ('mined the far blocks, left the one right in front'). Turns the head straight down-forward onto it, breaks it, then resumes the sweep. Body level only (never digs below the feet, no fall risk), and does NOT narrow the sweep, so flat throughput is unchanged (~20 BPS).")
        .defaultValue(true)
        .visible(() -> mineMode.get() == MineMode.Sweep)
        .build()
    );

    private final Setting<Boolean> diagnostics = sgGeneral.add(new BoolSetting.Builder()
        .name("diagnostics")
        .description("Log a per-second mining throughput/stall breakdown to chat (down vs flat BPS, eases/block, crosshair-arrival stalls, state flips, walk-past-reachable). For tuning; leave off normally.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> debugObserveManual = sgGeneral.add(new BoolSetting.Builder()
        .name("debug-observe-manual")
        .description("Debug: SuperMiner takes NO control — it only WATCHES you mine by hand and logs your blocks/sec, attack-key hold %, head turn speed and walk % each second, so your manual technique can be captured and replicated. Enable this, then mine manually; disable to mine normally.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> humanize = sgHumanize.add(new BoolSetting.Builder()
        .name("humanize")
        .description("Add human input cadence (reaction delay, inter-block pauses). Adaptive mode only.")
        .defaultValue(true)
        .visible(() -> mineMode.get() == MineMode.Adaptive)
        .build()
    );

    private final Setting<Integer> reactionDelay = sgHumanize.add(new IntSetting.Builder()
        .name("reaction-delay")
        .description("Max ticks of reaction delay before the first swing on a new block (randomized 0..N).")
        .defaultValue(3)
        .min(0).max(10).sliderRange(0, 10)
        .visible(() -> mineMode.get() == MineMode.Adaptive && humanize.get())
        .build()
    );

    private final Setting<Integer> interBlockPause = sgHumanize.add(new IntSetting.Builder()
        .name("inter-block-pause")
        .description("Max ticks of pause after a block breaks before the next (randomized 0..N).")
        .defaultValue(4)
        .min(0).max(20).sliderRange(0, 20)
        .visible(() -> mineMode.get() == MineMode.Adaptive && humanize.get())
        .build()
    );

    private final Setting<Integer> maxAirborneWait = sgHumanize.add(new IntSetting.Builder()
        .name("max-airborne-wait")
        .description("Max ticks to wait to land before mining a penalized block in the air (0 = mine in air at once).")
        .defaultValue(12)
        .min(0).max(60).sliderRange(0, 60)
        .visible(() -> mineMode.get() == MineMode.Adaptive)
        .build()
    );

    private final Setting<Double> range = sgGeneral.add(new DoubleSetting.Builder()
        .name("range")
        .description("Maximum range to mine blocks.")
        .defaultValue(4.5)
        .min(1).max(6).sliderRange(1, 6)
        .build()
    );

    private final Setting<Boolean> onlyPickaxe = sgGeneral.add(new BoolSetting.Builder()
        .name("only-pickaxe")
        .description("Only mine when holding a pickaxe.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> holdReset = sgGeneral.add(new BoolSetting.Builder()
        .name("hold-reset")
        .description("Periodically release and re-press attack key to prevent stuck mining.")
        .defaultValue(false)
        .visible(() -> mineMode.get() == MineMode.Hold)
        .build()
    );

    private final Setting<Double> holdResetInterval = sgGeneral.add(new DoubleSetting.Builder()
        .name("hold-reset-interval")
        .description("Interval in seconds between hold resets.")
        .defaultValue(2.0)
        .min(0.5).max(10.0).sliderRange(0.5, 10.0)
        .visible(() -> mineMode.get() == MineMode.Hold && holdReset.get())
        .build()
    );

    // --- Mining Area ---

    private final Setting<Boolean> useArea = sgArea.add(new BoolSetting.Builder()
            .name("use-area")
            .description("Only mine blocks within the defined area.")
            .defaultValue(true)
            .build()
    );

    private final Setting<BlockPos> pos1 = sgArea.add(new BlockPosSetting.Builder()
        .name("pos-1")
        .description("First corner of the mining area.")
        .defaultValue(BlockPos.ORIGIN)
        .visible(useArea::get)
        .build()
    );

    private final Setting<BlockPos> pos2 = sgArea.add(new BlockPosSetting.Builder()
        .name("pos-2")
        .description("Second corner of the mining area.")
        .defaultValue(BlockPos.ORIGIN)
        .visible(useArea::get)
        .build()
    );


    private final Setting<Boolean> layerMining = sgArea.add(new BoolSetting.Builder()
        .name("layer-mining")
        .description("Mine area in layers from top to bottom.")
        .defaultValue(false)
        .visible(useArea::get)
        .build()
    );

    private final Setting<Integer> layerHeight = sgArea.add(new IntSetting.Builder()
        .name("layer-height")
        .description("Number of Y levels per layer.")
        .defaultValue(2)
        .min(1).max(5).sliderRange(1, 5)
        .visible(() -> useArea.get() && layerMining.get())
        .build()
    );

    private final Setting<Boolean> topToBottom = sgArea.add(new BoolSetting.Builder()
        .name("top-to-bottom")
        .description("Mine from top to bottom (ON) or bottom to top (OFF).")
        .defaultValue(true)
        .visible(() -> useArea.get() && layerMining.get())
        .build()
    );

    // --- Rotation ---

    private final Setting<Boolean> rotate = sgRotation.add(new BoolSetting.Builder()
        .name("rotate")
        .description("Rotate towards blocks while mining. Walking always rotates toward the path.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Double> rotationSpeed = sgRotation.add(new DoubleSetting.Builder()
        .name("rotation-speed")
        .description("Walking/returning turn speed (degrees per tick). Mining now uses the time-based transition below.")
        .defaultValue(25.0)
        .min(1).max(180).sliderRange(1, 180)
        .build()
    );

    private final Setting<Integer> transitionTime = sgRotation.add(new IntSetting.Builder()
        .name("transition-time")
        .description("Base milliseconds to ease the head to the next block (scaled by turn distance).")
        .defaultValue(150)
        .min(1).max(1000).sliderRange(1, 1000)
        .visible(rotate::get)
        .build()
    );

    private final Setting<Integer> transitionTimeRandom = sgRotation.add(new IntSetting.Builder()
        .name("transition-time-random")
        .description("Extra random milliseconds added to the transition time, per block (0..N).")
        .defaultValue(120)
        .min(0).max(1000).sliderRange(0, 1000)
        .visible(rotate::get)
        .build()
    );

    private final Setting<Double> maxTurnSpeed = sgRotation.add(new DoubleSetting.Builder()
        .name("max-turn-speed")
        .description("Cap head-turn speed (degrees/second) for both mining AND walking/returning turns. Large or opposite turns are stretched to stay under it and start gently, so leaving a block to go to another target eases instead of snapping. 0 = no limit (old snap).")
        .defaultValue(320.0)
        .min(0).max(1000).sliderRange(60, 600)
        .visible(rotate::get)
        .build()
    );

    private final Setting<Integer> headSmoothing = sgRotation.add(new IntSetting.Builder()
        .name("head-smoothing")
        .description("Milliseconds of smoothing on the FINAL applied head rotation, whatever produced it. Every driver hands the frame a position, so a hand-off (mining -> walking), a retarget, a sweep endpoint reversal or the wobble switching on moves the head in a single frame — a teleport or an instant change of direction, neither of which a hand on a mouse can do. This tracks the commanded aim instead of being assigned it, so the head's velocity is always continuous. Costs no throughput: a constant-speed sweep is tracked with zero lag, only the starts/stops/reversals get rounded off. Higher = softer and heavier; 0 = off (old instant behaviour).")
        .defaultValue(40)
        .min(0).max(200).sliderRange(0, 120)
        .build()
    );

    private final Setting<Double> curveAmount = sgRotation.add(new DoubleSetting.Builder()
        .name("curve-amount")
        .description("How much the head arcs into the block (Bezier bow); 0 = straight line.")
        .defaultValue(1.0)
        .min(0).max(5).sliderRange(0, 5)
        .visible(rotate::get)
        .build()
    );

    private final Setting<Boolean> settleDrift = sgRotation.add(new BoolSetting.Builder()
        .name("settle-drift")
        .description("Sometimes add a second small drift to a farther point on the block, like a human settling the aim.")
        .defaultValue(true)
        .visible(rotate::get)
        .build()
    );

    private final Setting<Double> smallTurnSnap = sgRotation.add(new DoubleSetting.Builder()
        .name("small-turn-snap")
        .description("Snap-through with a fast ~1-tick micro-hop for block-to-block re-aims at or below this angle (degrees), instead of the humanized ease. This is the flat-mining throughput fix: the tiny turn to a neighbour otherwise holds the break gate shut ~2-3 ticks/block. The snap is NOT limited by max-turn-speed (a human flicks between adjacent blocks just as fast), so raising this trades humanization for BPS; large repositioning turns above it keep the full eased turn. Higher = faster but snappier-looking. 0 = disabled (fully humanized, old behaviour).")
        .defaultValue(30.0)
        .min(0).max(90).sliderRange(0, 60)
        .visible(rotate::get)
        .build()
    );

    private final Setting<Boolean> pauseOnScreen = sgRotation.add(new BoolSetting.Builder()
        .name("pause-on-screen")
        .description("Stop mining and let go of the camera while any screen is open (inventory, chest, shop, pause menu). Vanilla physically cannot turn the head with a screen open — the mouse is ungrabbed and no rotation is fed in — so look packets during that window are a contradiction the server can log directly. Leave this on.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> restoreRotation = sgRotation.add(new BoolSetting.Builder()
        .name("restore-rotation")
        .description("Restore player rotation to last mining position when deactivating.")
        .defaultValue(true)
        .visible(rotate::get)
        .build()
    );

    private final Setting<Double> minPitch = sgRotation.add(new DoubleSetting.Builder()
        .name("min-pitch")
        .description("Minimum pitch (looking up). Negative = looking up. -90 = straight up.")
        .defaultValue(-60.0)
        .min(-90).max(0).sliderRange(-90, 0)
        .visible(rotate::get)
        .build()
    );

    private final Setting<Double> maxPitch = sgRotation.add(new DoubleSetting.Builder()
        .name("max-pitch")
        .description("Maximum pitch (looking down). Positive = looking down. 90 = straight down.")
        .defaultValue(85.0)
        .min(0).max(90).sliderRange(0, 90)
        .visible(rotate::get)
        .build()
    );

    // --- Pathfinder ---

    private final Setting<Boolean> usePathfinder = sgPathfinder.add(new BoolSetting.Builder()
        .name("use-pathfinder")
        .description("Use pathfinder to walk to mining area.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> autoWalk = sgPathfinder.add(new BoolSetting.Builder()
        .name("auto-walk")
        .description("Automatically walk along the path.")
        .defaultValue(true)
        .visible(usePathfinder::get)
        .build()
    );

    private final Setting<Boolean> allowSprint = sgPathfinder.add(new BoolSetting.Builder()
        .name("allow-sprint")
        .description("Allow sprinting when walking to target.")
        .defaultValue(true)
        .visible(() -> usePathfinder.get() && autoWalk.get())
        .build()
    );

    private final Setting<Boolean> allowJump = sgPathfinder.add(new BoolSetting.Builder()
        .name("allow-jump")
        .description("Allow jumping when walking to target.")
        .defaultValue(true)
        .visible(() -> usePathfinder.get() && autoWalk.get())
        .build()
    );

    private final Setting<Integer> maxDescentDepth = sgPathfinder.add(new IntSetting.Builder()
        .name("max-descent-depth")
        .description("How many layers below the TOP of the mine the bot may dig before descent is blocked. It then strip-mines the top band and lets the mine's reset teleport it back up, instead of boring to the bottom and stalling at ~1 BPS. If the band runs out of blocks in range it descends anyway (no lock-up). 0 disables the cap (legacy descent). Sweep mode, no fixed area.")
        .defaultValue(5)
        .min(0).max(64).sliderRange(0, 32)
        .visible(() -> mineMode.get() == MineMode.Sweep && !useArea.get())
        .build()
    );

    private final Setting<Integer> ascendChance = sgPathfinder.add(new IntSetting.Builder()
        .name("ascend-chance")
        .description("Chance, in percent, of climbing ONE layer UP onto an adjacent ledge - offered when a standable ledge is right next to you AND standing on it would put more mineable mass in reach than staying where you are. This is the chance PER ROLL, and the roll repeats about every 1.5s for as long as such a ledge is beside you - so the realised rate over a several-second episode is much higher than the number (at 35 it is ~58% after 3s, ~82% after 6s). 0 disables (never climb, the old behaviour). Never climbs above the height the current mine cycle started at. Sweep mode, no fixed area.")
        .defaultValue(35)
        .min(0).max(100).sliderRange(0, 100)
        .visible(() -> mineMode.get() == MineMode.Sweep && !useArea.get()
            && usePathfinder.get() && autoWalk.get() && allowJump.get())
        .build()
    );

    private final Setting<Boolean> useSneak = sgPathfinder.add(new BoolSetting.Builder()
        .name("use-sneak")
        .description("Hold sneak while mining (releases when jumping).")
        .defaultValue(false)
        .visible(usePathfinder::get)
        .build()
    );

    private final Setting<Integer> pathfindMaxIterations = sgPathfinder.add(new IntSetting.Builder()
        .name("max-iterations")
        .description("Maximum pathfinding iterations (higher = slower but more thorough).")
        .defaultValue(5000)
        .min(500).max(50000).sliderRange(500, 20000)
        .visible(usePathfinder::get)
        .build()
    );

    private final Setting<Integer> maxFallHeight = sgPathfinder.add(new IntSetting.Builder()
        .name("max-fall-height")
        .description("Maximum blocks to fall during pathfinding.")
        .defaultValue(3)
        .min(1).max(10).sliderRange(1, 10)
        .visible(usePathfinder::get)
        .build()
    );

    private final Setting<Boolean> smoothPath = sgPathfinder.add(new BoolSetting.Builder()
        .name("smooth-path")
        .description("Smooth the calculated path for more natural movement.")
        .defaultValue(true)
        .visible(usePathfinder::get)
        .build()
    );

    private final Setting<Boolean> returnToArea = sgPathfinder.add(new BoolSetting.Builder()
        .name("return-to-area")
        .description("Automatically return to mining area if player leaves it.")
        .defaultValue(true)
        .visible(useArea::get)
        .build()
    );

    private final Setting<Boolean> pauseMiningWhileMoving = sgPathfinder.add(new BoolSetting.Builder()
        .name("pause-mining-while-moving")
        .description("Don't mine while actively walking. Helps avoid anticheat detection.")
        .defaultValue(false)
        .visible(usePathfinder::get)
        .build()
    );

    private final Setting<Boolean> creepIntoWall = sgPathfinder.add(new BoolSetting.Builder()
        .name("creep-into-wall")
        .description("Sweep mode: hold forward INTO the wall while mining so the face keeps feeding new blocks at ideal reach (this is what manual mining does — hold LMB AND walk forward, ~20 BPS). Without it the bot mines the static reachable strip then hands off to a WALKING reposition every ~0.5s (the \"spins more than it digs\" churn). Only pushes when a solid mineable block is right in front (never off ledges / while digging straight down). Auto-disabled while pause-mining-while-moving is on.")
        .defaultValue(true)
        .visible(() -> mineMode.get() == MineMode.Sweep)
        .build()
    );

    private final Setting<Integer> maxReturnDistance = sgPathfinder.add(new IntSetting.Builder()
        .name("max-return-distance")
        .description("Maximum distance from area to attempt returning (blocks).")
        .defaultValue(32)
        .min(5).max(100).sliderRange(5, 100)
        .visible(() -> useArea.get() && returnToArea.get())
        .build()
    );

    private final Setting<Double> miningDistance = sgPathfinder.add(new DoubleSetting.Builder()
        .name("mining-distance")
        .description("Target distance to blocks when pathfinding (closer = more thorough mining).")
        .defaultValue(1.0)
        .min(1.0).max(5.0).sliderRange(1.0, 5.0)
        .visible(usePathfinder::get)
        .build()
    );

    private final Setting<Integer> minBlocksToMove = sgPathfinder.add(new IntSetting.Builder()
        .name("min-blocks-to-move")
        .description("Minimum percentage of blocks that must be mined before moving to next area (0-100%).")
        .defaultValue(50)
        .min(0).max(100).sliderRange(0, 100)
        .visible(usePathfinder::get)
        .build()
    );

    private final Setting<Boolean> renderPath = sgPathfinder.add(new BoolSetting.Builder()
        .name("render-path")
        .description("Render the calculated path.")
        .defaultValue(true)
        .visible(usePathfinder::get)
        .build()
    );

    private final Setting<SettingColor> pathColor = sgPathfinder.add(new ColorSetting.Builder()
        .name("path-color")
        .description("Color of the path render.")
        .defaultValue(new SettingColor(0, 150, 255, 200))
        .visible(() -> usePathfinder.get() && renderPath.get())
        .build()
    );

    // --- Block Filter ---

    private final Setting<ListMode> listMode = sgFilter.add(new EnumSetting.Builder<ListMode>()
        .name("list-mode")
        .description("Selection mode for block filter.")
        .defaultValue(ListMode.Blacklist)
        .build()
    );

    private final Setting<List<Block>> blacklist = sgFilter.add(new BlockListSetting.Builder()
        .name("blacklist")
        .description("Blocks that will NOT be mined.")
        .visible(() -> listMode.get() == ListMode.Blacklist)
        .build()
    );

    private final Setting<List<Block>> whitelist = sgFilter.add(new BlockListSetting.Builder()
        .name("whitelist")
        .description("Only these blocks will be mined.")
        .visible(() -> listMode.get() == ListMode.Whitelist)
        .build()
    );

    private final Setting<List<BlockPriority>> blockPriorities = sgFilter.add(new BlockPriorityListSetting.Builder()
        .name("block-priorities")
        .description("Break these blocks first when several are within reach. Higher number = higher priority; a block in no row is 0 (ordinary). This is an ORDER, not a filter — 0 still gets mined, and what may be mined at all is still list-mode's job. It never sends the miner walking to a distant priority block, and it never unlocks digging below your feet.")
        .build()
    );

    private final Setting<Integer> priorityStrength = sgFilter.add(new IntSetting.Builder()
        .name("priority-strength")
        .description("How much the priority number is worth, in percent. 100 = priority decides between anything within reach; ~60 = a strong preference that still yields to a much cheaper neighbour; 0 = off. Influence is capped at a 90 degree head turn regardless, so a priority block BEHIND you can never win. If the head starts jumping between scattered ore instead of making one smooth pass, lower this — that is the intended knob.")
        .defaultValue(100)
        .min(0).max(100).sliderRange(0, 100)
        .visible(() -> !blockPriorities.get().isEmpty())
        .build()
    );

    // --- Failsafe ---
    //
    // Detect, confirm, then react — in that order and never faster. A detector only
    // ever raises a suspicion; a single randomised window decides what to do about
    // it. See the failsafe package for why each of those three stages exists.

    private final Setting<Boolean> respectServerRotation = sgFailsafe.add(new BoolSetting.Builder()
        .name("respect-server-rotation")
        .description("When the server turns your head, let go of the camera instead of dragging it back. Independent of the failsafe below, and worth leaving on regardless: snapping back to the previous aim within ~40ms is not something a hand on a mouse does, and Grim's BadPacketsB flags a forced rotation the client never echoed. It is also what makes the rotation check below mean anything — a head that fights back always looks like it was never moved.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> failsafe = sgFailsafe.add(new BoolSetting.Builder()
        .name("failsafe")
        .description("React when something happens that a grinding player would react to: the server turns your head, teleports you, or someone stands over you. Off means the module mines straight through all of it, which is what human review actually notices.")
        .defaultValue(true)
        .build()
    );

    private final Setting<FailsafeReaction> failsafeReaction = sgFailsafe.add(new EnumSetting.Builder<FailsafeReaction>()
        .name("failsafe-reaction")
        .description("Pause: drop everything for the hold below, then carry on by itself. Disable: switch the module off. AlertOnly: report and keep mining — use it to tune the thresholds against a live server before trusting the reaction.")
        .defaultValue(FailsafeReaction.Pause)
        .visible(failsafe::get)
        .build()
    );

    private final Setting<Boolean> failsafeRotationCheck = sgFailsafe.add(new BoolSetting.Builder()
        .name("failsafe-rotation")
        .description("Trip when a server-forced rotation is still in effect after the confirmation window. The classic staff probe.")
        .defaultValue(true)
        .visible(failsafe::get)
        .build()
    );

    private final Setting<Boolean> failsafeTeleportCheck = sgFailsafe.add(new BoolSetting.Builder()
        .name("failsafe-teleport")
        .description("Trip when the server moves you and you are still displaced afterwards. OFF by default because a mine that RESETS teleports you every cycle, and that is not an intervention — turn this on only if your mine does not, or raise the distance past whatever the reset moves you.")
        .defaultValue(false)
        .visible(failsafe::get)
        .build()
    );

    private final Setting<Boolean> failsafeProximityCheck = sgFailsafe.add(new BoolSetting.Builder()
        .name("failsafe-player-nearby")
        .description("Trip when another player has stood close for the hold time. OFF by default: on a shared public mine somebody is always nearby, and pausing every few minutes is a pattern of its own.")
        .defaultValue(false)
        .visible(failsafe::get)
        .build()
    );

    private final Setting<Boolean> failsafeWorldChangeCheck = sgFailsafe.add(new BoolSetting.Builder()
        .name("failsafe-world-change")
        .description("Trip when the world goes away under you — a warp, a dimension change, a server move.")
        .defaultValue(true)
        .visible(failsafe::get)
        .build()
    );

    private final Setting<Double> failsafeRotationThreshold = sgFailsafe.add(new DoubleSetting.Builder()
        .name("failsafe-rotation-degrees")
        .description("How far the server has to turn your head before it counts. Measured the short way round, so the +-180 seam and an accumulated yaw are not false positives.")
        .defaultValue(10.0)
        .min(1).max(90).sliderRange(1, 90)
        .visible(() -> failsafe.get() || respectServerRotation.get())
        .build()
    );

    private final Setting<Integer> failsafeRotationEchoWindow = sgFailsafe.add(new IntSetting.Builder()
        .name("failsafe-rotation-echo-window")
        .description("How far back a look angle still counts as one of YOUR OWN, in milliseconds. The server's copy of your rotation is always at least a round trip stale, and a setback or a resync sends that stale copy straight back to you — at sweep speeds one tick of lag is already three times the threshold above, so without this the check trips on every setback the server ever sends. A rotation you held inside this window is an echo; one you never held is somebody's choice. Raise it if the check still fires on a laggy server; lower it if you want a staff rotation INTO the arc you were just sweeping to count. 0 = off (every server look counts).")
        .defaultValue(1000)
        .min(0).max(3000).sliderRange(0, 3000)
        .visible(() -> failsafe.get() && failsafeRotationCheck.get())
        .build()
    );

    private final Setting<Double> failsafeTeleportDistance = sgFailsafe.add(new DoubleSetting.Builder()
        .name("failsafe-teleport-blocks")
        .description("How far the server has to move you before it counts. Relative corrections are resolved first, so ordinary resyncs never register.")
        .defaultValue(10.0)
        .min(1).max(64).sliderRange(1, 64)
        .visible(() -> failsafe.get() && failsafeTeleportCheck.get())
        .build()
    );

    private final Setting<Double> failsafeProximityRadius = sgFailsafe.add(new DoubleSetting.Builder()
        .name("failsafe-player-radius")
        .description("How close another player has to be to start the dwell clock.")
        .defaultValue(4.0)
        .min(1).max(16).sliderRange(1, 16)
        .visible(() -> failsafe.get() && failsafeProximityCheck.get())
        .build()
    );

    private final Setting<Integer> failsafeProximityHold = sgFailsafe.add(new IntSetting.Builder()
        .name("failsafe-player-hold")
        .description("Milliseconds another player must stay inside the radius. Someone walking past should never trip it; someone still there seconds later is watching.")
        .defaultValue(6000)
        .min(500).max(60000).sliderRange(500, 30000)
        .visible(() -> failsafe.get() && failsafeProximityCheck.get())
        .build()
    );

    private final Setting<Integer> failsafeConfirmMs = sgFailsafe.add(new IntSetting.Builder()
        .name("failsafe-confirm")
        .description("Milliseconds to wait before deciding whether an anomaly was real. If the head or the position came back on its own it was a resync — or the deliberate bait of moving you and moving you straight back, where reacting is the confession. Also the window the camera is handed back for.")
        .defaultValue(500)
        .min(100).max(3000).sliderRange(100, 2000)
        .visible(() -> failsafe.get() || respectServerRotation.get())
        .build()
    );

    private final Setting<Integer> failsafeReactDelay = sgFailsafe.add(new IntSetting.Builder()
        .name("failsafe-react-delay")
        .description("Milliseconds between confirming and acting, plus the random extra below. Reacting to a staff check within one tick tells them more than mining through it would. Movement is already frozen during this wait.")
        .defaultValue(2000)
        .min(0).max(15000).sliderRange(0, 10000)
        .visible(failsafe::get)
        .build()
    );

    private final Setting<Integer> failsafeReactDelayRandom = sgFailsafe.add(new IntSetting.Builder()
        .name("failsafe-react-delay-random")
        .description("Uniform random milliseconds added to the delay above, so the reaction latency never repeats. A constant latency is measurable, and a measurable constant is a signature.")
        .defaultValue(1500)
        .min(0).max(10000).sliderRange(0, 5000)
        .visible(failsafe::get)
        .build()
    );

    private final Setting<Integer> failsafePauseSeconds = sgFailsafe.add(new IntSetting.Builder()
        .name("failsafe-pause")
        .description("Seconds to stay stopped after a Pause reaction before resuming on your own.")
        .defaultValue(30)
        .min(1).max(600).sliderRange(1, 300)
        .visible(() -> failsafe.get() && failsafeReaction.get() == FailsafeReaction.Pause)
        .build()
    );

    // --- Render ---

    private final Setting<Boolean> render = sgRender.add(new BoolSetting.Builder()
        .name("render")
        .description("Render the block being mined and area.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> renderBlocksToMine = sgRender.add(new BoolSetting.Builder()
        .name("render-blocks-to-mine")
        .description("Render all blocks in the mining list.")
        .defaultValue(false)
        .visible(render::get)
        .build()
    );

    private final Setting<Boolean> renderCurrentTarget = sgRender.add(new BoolSetting.Builder()
        .name("render-current-target")
        .description("Render the block currently being mined.")
        .defaultValue(true)
        .visible(render::get)
        .build()
    );

    private final Setting<Boolean> renderNextTarget = sgRender.add(new BoolSetting.Builder()
        .name("render-next-target")
        .description("Render the next block to walk to when no reachable blocks nearby.")
        .defaultValue(true)
        .visible(render::get)
        .build()
    );

    private final Setting<Boolean> renderArea = sgRender.add(new BoolSetting.Builder()
        .name("render-area")
        .description("Render the mining area.")
        .defaultValue(true)
        .visible(() -> render.get() && useArea.get())
        .build()
    );

    private final Setting<ShapeMode> shapeMode = sgRender.add(new EnumSetting.Builder<ShapeMode>()
        .name("shape-mode")
        .description("How the shapes are rendered.")
        .defaultValue(ShapeMode.Both)
        .visible(render::get)
        .build()
    );

    private final Setting<SettingColor> sideColor = sgRender.add(new ColorSetting.Builder()
        .name("side-color")
        .description("The side color.")
        .defaultValue(new SettingColor(0, 255, 0, 50))
        .visible(render::get)
        .build()
    );

    private final Setting<SettingColor> lineColor = sgRender.add(new ColorSetting.Builder()
        .name("line-color")
        .description("The line color.")
        .defaultValue(new SettingColor(0, 255, 0, 255))
        .visible(render::get)
        .build()
    );

    private final Setting<SettingColor> areaSideColor = sgRender.add(new ColorSetting.Builder()
        .name("area-side-color")
        .description("The area side color.")
        .defaultValue(new SettingColor(255, 255, 0, 20))
        .visible(() -> render.get() && renderArea.get())
        .build()
    );

    private final Setting<SettingColor> areaLineColor = sgRender.add(new ColorSetting.Builder()
        .name("area-line-color")
        .description("The area line color.")
        .defaultValue(new SettingColor(255, 255, 0, 100))
        .visible(() -> render.get() && renderArea.get())
        .build()
    );

    private final Setting<SettingColor> currentTargetSideColor = sgRender.add(new ColorSetting.Builder()
        .name("current-target-side-color")
        .description("Side color of the block being mined.")
        .defaultValue(new SettingColor(255, 0, 0, 80))
        .visible(() -> render.get() && renderCurrentTarget.get())
        .build()
    );

    private final Setting<SettingColor> currentTargetLineColor = sgRender.add(new ColorSetting.Builder()
        .name("current-target-line-color")
        .description("Line color of the block being mined.")
        .defaultValue(new SettingColor(255, 0, 0, 255))
        .visible(() -> render.get() && renderCurrentTarget.get())
        .build()
    );

    private final Setting<SettingColor> nextTargetSideColor = sgRender.add(new ColorSetting.Builder()
        .name("next-target-side-color")
        .description("Side color of the next block to walk to.")
        .defaultValue(new SettingColor(0, 150, 255, 60))
        .visible(() -> render.get() && renderNextTarget.get())
        .build()
    );

    private final Setting<SettingColor> nextTargetLineColor = sgRender.add(new ColorSetting.Builder()
        .name("next-target-line-color")
        .description("Line color of the next block to walk to.")
        .defaultValue(new SettingColor(0, 150, 255, 255))
        .visible(() -> render.get() && renderNextTarget.get())
        .build()
    );

    // =========================================================================
    // Runtime State
    // =========================================================================

    private MinerState state = MinerState.IDLE;
    private final List<BlockPos> blocksToMine = new ArrayList<>();
    private final Set<BlockPos> blocksToMineSet = new HashSet<>();
    private int scanTicks = 0;

    // Block -> configured mining priority level, flattened from the
    // block-priorities setting. Rebuilt at the top of every scanBlocks() rather
    // than from an onChanged hook: the map depends only on settings, so a
    // scan-rate rebuild is always fresh and costs nothing at a handful of
    // entries, and it does not depend on whether Meteor fires onChanged when a
    // setting is loaded from NBT.
    private final Map<Block, Integer> priorityMap = new HashMap<>();

    // Cross-tick memo of player-eye reachability / aim points: findBestReachableBlock,
    // hasLocalMass, collectAimCandidates and findNextTarget all raycast the same
    // blocks, and these results only change when the eye moves, the mined block
    // breaks, or a periodic rescan runs — so entries persist across ticks and are
    // invalidated selectively (see the onTick invalidation triggers below and
    // invalidateAround). AIM_MISS marks a block proven unreachable (vs. absent ==
    // not yet computed).
    private final Map<Long, Vec3d> aimPointMemo = new HashMap<>();
    private static final Vec3d AIM_MISS = new Vec3d(Double.NaN, Double.NaN, Double.NaN);

    // Cross-tick memo of the eye-independent per-block facts (state, hardness,
    // break delta/ticks, accessibility) that collectAimCandidates,
    // findBestReachableBlock, hasLocalMass and findNextTarget each recompute
    // for the same block. Persists across ticks; invalidated selectively (held
    // tool change, the watched block breaking, or a periodic rescan).
    private final Map<Long, BlockEval> evalMemo = new HashMap<>();

    // Selective invalidation state for aimPointMemo/evalMemo (see onTick and
    // invalidateAround): the eye position and held item as of the last cache
    // refresh, and the block currently being watched for a completed break.
    private Vec3d lastEvalEyePos;
    private net.minecraft.item.Item lastHeldItem;
    private BlockPos evalBreakWatch;
    private static final double EVAL_EYE_EPS = 0.25;

    // Per-tick memo of the walk target: findWalkTarget is queried 2-3x per tick,
    // so compute it once and advance its 40-tick staleness age once per tick.
    private BlockPos walkTargetTick = null;
    private boolean walkTargetTickValid = false;

    // Per-tick memo of the "layer done → descend" decision (see descendNow /
    // LayerDescentPolicy). Queried by both block selectors each tick.
    private boolean descendNowTick = false;
    private boolean descendNowValid = false;

    // Per-tick memo of the last-resort "grind the stuck block anyway" valve (see
    // stuckOverride). True only when every in-range breakable block is
    // stuck-excluded, so a lone stubborn block gets ground instead of idling.
    private boolean stuckOverrideTick = false;
    private boolean stuckOverrideValid = false;

    // Free-Sweep descent depth cap (see DescentDepthPolicy /
    // docs/superpowers/specs/2026-07-09-superminer-descent-depth-cap-design.md):
    // the top of the current mine = the highest feet-Y seen this cycle. A mine
    // reset teleports the player to the top, which raises feet-Y, so max() re-
    // anchors this to the mine top automatically (free-Sweep has no reset event).
    private int cycleTopY = Integer.MIN_VALUE;

    // Layer ascent (see AscentPolicy). A non-null ascentTarget means a hop onto
    // that ledge is COMMITTED: descendNow() yields so the floor stops being eaten,
    // and tickWalking drives the hop until the feet reach the ledge or the deadline
    // expires. ascentCooldownUntil is a wall-clock (nowMs) stamp gating the next
    // evaluation of the fork.
    private BlockPos ascentTarget = null;
    private int ascentDeadline = 0;
    private long ascentCooldownUntil = 0L;
    // Post-landing settle window (nowMs stamp): while it runs, descent is
    // suppressed so the freshly-climbed layer gets worked instead of being dug
    // back through immediately. Only ever stamped by a completed hop, so it
    // stays 0 in every configuration where the ascent cannot arm.
    private long ascentSettleUntil = 0L;

    // Target
    private BlockPos targetBlock = null;
    private BlockPos nextTarget = null;

    // --- Diagnostics (only mutated while diagnostics.get(); emits one chat line/sec) ---
    private long diagWinStartMs = 0;
    private int diagWinBrokeDown = 0, diagWinBrokeFlat = 0; // blocks broken below feet vs at/above
    private int diagWinMiningTicks = 0, diagWinWalkingTicks = 0, diagWinIdleTicks = 0;
    private int diagWinStateFlips = 0;      // MINING<->WALKING<->IDLE transitions
    private int diagWinStallTicks = 0;      // MINING ticks the break gate waited on crosshair arrival
    private int diagWinTransitions = 0;     // scheduleTransition (eased head-turn) calls
    private int diagWinSnaps = 0;           // of those, small-turn snap-throughs (Fix #1 firing)
    private int diagWinCandSum = 0;         // sum of in-range candidate counts over mining ticks
    private int diagWinWalkPastReachable = 0; // times mineBeatsWalk chose WALK with a reachable block present
    private int diagWinFwdTicks = 0;        // MINING ticks the creep-into-wall pressed forward
    private int diagWinStuckExcluded = 0;   // unbreakable blocks excluded this window (STUCK_BREAK_TICKS)
    private int diagWinFrontDrillTicks = 0; // MINING ticks the front-drill preemption supplied the aim
    private int diagWinReseeds = 0;          // mid-episode sweep-face re-seeds this window (stale-face re-aims)
    private int diagWinAscents = 0;
    // Arming funnel, each stage a subset of the one before it: how often the fork
    // was evaluated at all, of those how often a standable ledge existed, of those
    // how often it carried enough NEW mass to be worth a hop, and of those how
    // often the dice said go. A zero at any stage names the gate that is starving
    // the feature — the readout that was missing when the descendNow()-gated
    // version shipped and silently never fired.
    private int diagWinAscEvals = 0;
    private int diagWinAscLedges = 0;
    private int diagWinAscMass = 0;
    private int diagWinAscRolls = 0;
    private long bpsWatchId = Long.MIN_VALUE; // block under the crosshair we're breaking (accurate BPS count)
    private MinerState diagLastState = null;

    // --- Manual-mining observation (debug-observe-manual) ---
    private long obsWinStartMs = 0;
    private int obsTicks = 0, obsAttackHeldTicks = 0, obsMovingTicks = 0, obsOnBlockTicks = 0;
    private int obsBroke = 0;
    private BlockPos obsLastCrosshair = null;
    private double obsHeadTravelDeg = 0;
    private float obsLastYaw = 0, obsLastPitch = 0;
    private boolean obsHaveLast = false;

    // Rotation
    private float serverYaw, serverPitch; // the applied rotation (frame-written)
    private float lastMiningYaw, lastMiningPitch;
    private long lastSweepFrameMs = Long.MIN_VALUE; // per-frame dt for Sweep-mode constant-velocity drive
    // Aperiodic head jitter overlaid on the sweep glide (see RotationJitter).
    private final RotationJitter rotJitter = new RotationJitter(new Random());
    private long lastJitterFrameMs = Long.MIN_VALUE; // per-frame dt for the jitter walk
    private long sweepEndpointId = Long.MIN_VALUE;   // current Sweep pass endpoint (a far block), held until reached
    private long frontDrillId = Long.MIN_VALUE;      // latched front-drill block, held until it breaks (drops out of candidates)
    private float sweepFaceYaw;                       // frozen forward heading (candidate centroid) the sweep cone is bounded to
    private boolean sweepFaceValid = false;           // re-seeds sweepFaceYaw once per MINING episode

    // Render-frame rotation driver: the tick decides the target + schedules the
    // motion; onRender samples it by wall-clock time and applies it to the
    // player, so aiming is smooth at the frame rate, not quantized to 20 Hz.
    private RotationController rot;          // walking/returning FOLLOW turn
    private EaseRotation miningRot;          // mining eased block-to-block transition
    // Output choke point: every driver's position command passes through this
    // before it reaches the player, so no hand-off, retarget or wobble edge can
    // move the head discontinuously. See RotationSlew.
    private final RotationSlew slew = new RotationSlew();
    private long lastRotFrameMs = Long.MIN_VALUE; // per-frame dt for the slew
    // Reactive layer: watches for the things a grinding player would react to and
    // decides what to do about them. All of its judgement lives in the failsafe
    // package (pure + unit-tested); this field is the only handle the module keeps.
    // volatile: written on the client thread in onActivate, read on the netty
    // thread by the packet handler.
    private volatile SuperMinerFailsafe failsafeLayer;

    // --- Notifications ---
    //
    // The module publishes facts; every judgement about what to do with them lives
    // in the notify package. See AlertDispatcher for why the rate limits are
    // per-kind and not one shared window.

    private final NotifySettings notifySettings = new NotifySettings(sgNotify);

    /** How many chat lines to keep. Larger than the maximum context setting so
     *  raising that setting mid-session still has history to draw on. */
    private static final int CHAT_RING = 64;
    /** Re-arm band for the low-health report, in HP. */
    private static final double LOW_HEALTH_HYSTERESIS = 2.0;

    private final ChatWatch chatWatch = new ChatWatch(CHAT_RING);
    private final SessionStats sessionStats = new SessionStats();
    private final HealthWatch healthWatch = new HealthWatch();

    private AlertNotifier notifier;
    private long lastStatusMs;

    private boolean cameraOwned = false;      // did the last frame actually apply our rotation?
    private final java.util.Random rotRandom = new java.util.Random();
    private boolean driveRotation = false;   // may the frame handler move the head?
    private boolean crosshairOnTarget = true;// gates the break until the ease arrives
    private float rotTargetYaw, rotTargetPitch;
    // Last sweep target seen in tickMining; a change means a genuine block->block
    // switch, which is when the head-turn ramp fires.
    private long prevSweepTargetId = SweepAimController.NO_TARGET;
    // Committed mining heading: the reference the sweep SELECTS against, frozen
    // across brief WALKING excursions so a reposition turn does not yank the aim
    // to a block behind the player (the "digs a block behind, then turns back"
    // oscillation). Re-synced to the live head once the player has genuinely
    // repositioned past AIM_REF_REPOSITION_DISTSQ (see AimReferencePolicy).
    private float aimRefYaw, aimRefPitch;
    private boolean aimRefValid = false;
    private double aimRefX, aimRefZ;
    private float clampMaxPitch = 90f;       // per-target endpoint pitch clamp (dig-down exempt)
    private static final float WALK_TURN_MULTIPLIER = 1.5f;  // face the path a bit faster than mining
    // Head-smoother speed ceiling = max(fastest driver, floor) * headroom. The
    // headroom is what lets it CATCH UP after a teleporting command without ever
    // throttling a legitimate turn; the floor covers the snap hop, which
    // deliberately ignores max-turn-speed.
    private static final float SLEW_SPEED_HEADROOM = 1.5f;
    private static final float SLEW_MIN_CEILING = 600f;      // deg/s
    private static final float MINE_TURN_MULTIPLIER = 2.0f;  // sweep between blocks faster than a plain walk turn

    // Sweep mining
    private SweepAimController sweep;
    private int emptyCandidateTicks = 0;

    // Sweep-mode block priority: tier for the endpoint pick, plus the focus latch
    // that keeps the aim on a slow priority block until it breaks. State and rules
    // live in SweepPriorityFocus; this file only wires it in.
    private final SweepPriorityFocus priorityFocus = new SweepPriorityFocus();

    // Mining action
    private boolean attackKeyPressed = false;
    private int holdResetTimer = 0;
    private boolean isInResetPause = false;
    private int resetPauseTicks = 0;

    // Adaptive break cadence
    private final BreakCadenceController cadence = new BreakCadenceController(new Random());
    private int tapCooldown = 0;
    private long breakTargetId = BreakCadenceController.NO_TARGET;
    private Block breakTargetType = null;

    // Pathfinding / movement
    private AStarPathfinder pathfinder;
    private PathExecutor pathExecutor;
    // Off-thread route computation: the stand-spot search + A* run on a worker,
    // the result is applied back on the client thread guarded by a generation
    // counter. Created in onActivate, shut down in onDeactivate.
    private PathfindingService pathService;
    private int pathFailures = 0;
    private int pathCooldown = 0;
    // The walk target the most recently SUBMITTED off-thread search was issued
    // for (in flight or done), set in calculatePath. The per-tick recompute/
    // cancel decision keys on this, NOT on the last *successful* target: keying
    // on success re-issued and cancelled the in-flight search every tick until
    // it succeeded, so any search longer than one tick (cold-JVM first
    // activation, or a long route) never survived to feed the executor. See
    // PathReuse#targetChanged.
    private BlockPos lastRequestedTarget = null;
    // Set by onTick's break-detection guard (c) when a broken block sits within
    // 1 block of a remaining path waypoint; consumed (and cleared) by the next
    // handlePathfinding recompute decision so a wall opening near the route
    // forces a fresh search instead of waiting out pathCooldown on a stale path.
    private boolean brokeNearPath = false;
    private int initialBlocksInRange = 0;
    private int walkingStuckTicks = 0;
    private BlockPos progressDest = null;
    private double bestProgressDist = Double.MAX_VALUE;
    private static final int WALKING_STUCK_THRESHOLD = 60; // 3 seconds

    // Walk-target exclusions + cached stand spot for the current walk target
    private WalkTargetExclusions walkExclusions = new WalkTargetExclusions(WALK_EXCLUSION_TTL);
    private int walkExclusionClearCooldown = 0;
    // Blocks that would not break under a held crosshair (server-protected /
    // occluding / wrong tool) — skipped by every mining selector for a TTL so the
    // sweep never freezes on them. See STUCK_BREAK_TICKS.
    private WalkTargetExclusions stuckBlocks = new WalkTargetExclusions(STUCK_BLOCK_TTL);

    private int stuckWatchTicks = 0;   // consecutive held-crosshair ticks the watched block hasn't broken
    private BlockPos standSpotTarget = null;
    private BlockPos standSpotCache = null;
    private BlockPos walkTargetCached = null;
    private int walkTargetCacheAge = 0;
    // Whether the current walk target is a genuine dense mass (cluster >=
    // MIN_VIABLE) rather than a lone-straggler fallback. Gates Sweep's speed-first
    // straggler abandonment: only skip leftovers when there is a REAL mass to go
    // to, else the bot would wander between distant stragglers mining nothing.
    private boolean walkTargetViable = false;
    private boolean walkTargetCachedViable = false;
    private int thinMassTicks = 0; // consecutive Sweep MINING ticks the face stayed thin
    private int crumbStopTicks = 0; // consecutive Sweep ticks only crumbs remained (→ full stop)
    private int mineStallTicks = 0; // consecutive MINING ticks with no break AND no forward progress (wedged)
    private Vec3d stallAnchor = null; // body position the stall watchdog measures progress against
    private int noBreakMiningTicks = 0; // consecutive MINING ticks with zero breaks (motion-agnostic wedge)
    private boolean sweepReaimNearest = false; // one-shot: next sweep pick snaps to the NEAREST block (stall re-aim)

    // Layer mining
    private int currentLayerIndex = 0;
    private int layerStuckCounter = 0;
    private int layerRestartCooldown = 0;

    // Return to area
    private BlockPos returnTarget = null;

    // =========================================================================
    // Constructor
    // =========================================================================

    public SuperMiner() {
        super(SmoleAddon.CATEGORY, "super-miner", "Mines blocks with realistic head movement pattern like a real player.");
    }

    // =========================================================================
    // Info String
    // =========================================================================

    @Override
    public String getInfoString() {
        String stateTag = switch (state) {
            case IDLE -> "Idle";
            case MINING -> "Mining";
            case WALKING -> "Walk";
            case RETURNING -> "Return";
        };
        if (useArea.get() && layerMining.get()) {
            int totalLayers = getTotalLayers();
            return stateTag + " L" + (currentLayerIndex + 1) + "/" + totalLayers + " [" + blocksToMine.size() + "]";
        }
        return stateTag + " [" + blocksToMine.size() + "]";
    }

    // =========================================================================
    // Lifecycle
    // =========================================================================

    @Override
    public void onActivate() {
        state = MinerState.IDLE;
        blocksToMine.clear();
        blocksToMineSet.clear();
        scanTicks = SCAN_INTERVAL; // scan on the first tick, then throttle

        diagWinStartMs = 0; // re-sync the diagnostics window on (re)activation
        diagLastState = null;
        diagWinBrokeDown = diagWinBrokeFlat = 0;
        diagWinMiningTicks = diagWinWalkingTicks = diagWinIdleTicks = 0;
        diagWinStateFlips = diagWinStallTicks = diagWinTransitions = diagWinSnaps = 0;
        diagWinCandSum = diagWinWalkPastReachable = diagWinFwdTicks = 0;
        diagWinStuckExcluded = diagWinFrontDrillTicks = diagWinReseeds = 0;
        bpsWatchId = Long.MIN_VALUE;
        stuckWatchTicks = 0;
        rotJitter.reset();
        lastJitterFrameMs = Long.MIN_VALUE;
        obsWinStartMs = 0; obsHaveLast = false; obsLastCrosshair = null;
        obsTicks = obsAttackHeldTicks = obsMovingTicks = obsOnBlockTicks = obsBroke = 0;
        obsHeadTravelDeg = 0;

        targetBlock = null;
        nextTarget = null;

        attackKeyPressed = false;
        holdResetTimer = 0;
        isInResetPause = false;
        resetPauseTicks = 0;

        pathfinder = new AStarPathfinder(
            pathfindMaxIterations.get(),
            maxFallHeight.get(),
            true,
            allowJump.get()
        );
        pathExecutor = new PathExecutor();
        pathExecutor.setAllowSprint(allowSprint.get());
        pathExecutor.setAllowJump(allowJump.get());
        pathService = new PathfindingService();
        pathFailures = 0;
        pathCooldown = 0;
        lastRequestedTarget = null;
        initialBlocksInRange = 0;

        sweep = new SweepAimController(SWEEP_FAILSAFE_TICKS, 100, new Random());
        rot = new RotationController();
        miningRot = new EaseRotation();
        driveRotation = false;
        cameraOwned = false;
        if (failsafeLayer == null) {
            failsafeLayer = new SuperMinerFailsafe(mc, new Random(), ChatUtils::warning);
        }
        failsafeLayer.reset();
        emptyCandidateTicks = 0;
        prevSweepTargetId = SweepAimController.NO_TARGET;
        aimRefValid = false;

        walkExclusions = new WalkTargetExclusions(WALK_EXCLUSION_TTL);
        walkExclusionClearCooldown = 0;
        stuckBlocks = new WalkTargetExclusions(STUCK_BLOCK_TTL);
        stuckWatchTicks = 0;
        descendNowValid = false;
        stuckOverrideValid = false;
        cycleTopY = mc.player != null ? mc.player.getBlockPos().getY() : Integer.MIN_VALUE;
        ascentTarget = null;
        ascentDeadline = 0;
        ascentCooldownUntil = 0L;
        ascentSettleUntil = 0L;
        standSpotTarget = null;
        standSpotCache = null;
        walkTargetCached = null;
        walkTargetCacheAge = 0;
        walkTargetViable = false;
        walkTargetCachedViable = false;
        thinMassTicks = 0;
        sweepFaceValid = false;
        mineStallTicks = 0;
        noBreakMiningTicks = 0;
        stallAnchor = null;

        // Start on the nearest layer that still has blocks: starting at the
        // top while standing at the bottom of a shaft points every walk
        // target at unreachable ceiling blocks, and starting on the already
        // spent layer underfoot never mines anything.
        currentLayerIndex = closestLayerToPlayer();
        layerStuckCounter = 0;
        layerRestartCooldown = 0;
        returnTarget = null;

        if (mc.player != null) {
            serverYaw = mc.player.getYaw();
            serverPitch = mc.player.getPitch();
            lastMiningYaw = serverYaw;
            lastMiningPitch = serverPitch;
            rot.sync(serverYaw, serverPitch);
            slew.reset();
            lastRotFrameMs = Long.MIN_VALUE;
        }

        long notifyActivateNow = nowMs();
        sessionStats.start(notifyActivateNow);
        healthWatch.reset();
        chatWatch.clear();
        lastStatusMs = notifyActivateNow;
        // Reset only what already exists: notifier(bot) is the lazy builder, so calling
        // it unconditionally here would need a delivering bot just to construct an
        // AlertNotifier, including the overwhelmingly common case of nobody having
        // SmoleBot configured yet. A notifier built later, on first notify(), starts
        // with clean per-kind rate limits anyway, so there is nothing to lose by
        // skipping the reset when none exists yet.
        if (notifier != null) notifier.reset();
        if (notifySettings.sessionEnabled()) {
            notify(NotifyEvent.of(NotifyKind.SESSION_START,
                "SuperMiner started", "Mining has begun.").withoutScreenshot());
        }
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
        if (notifySettings.sessionEnabled()) {
            long notifyDeactivateNow = nowMs();
            notify(NotifyEvent.of(NotifyKind.SESSION_END, "SuperMiner stopped",
                    "The session has ended.")
                .withoutScreenshot()
                .withFields(sessionFields(notifyDeactivateNow)));
        }

        exitState(state);
        blocksToMine.clear();
        blocksToMineSet.clear();
        priorityMap.clear();
        priorityFocus.reset();
        targetBlock = null;
        nextTarget = null;

        // Restore only while the head is still where WE last put it. Once it is not
        // — we stopped driving (idle, rotate off, a screen opened) and the player
        // took the mouse back — assigning the saved angle emits the whole difference
        // in a single packet, outside the slew and outside every bound it enforces.
        // The permitted case is by construction a sub-RESTORE_MAX_DEG write, and the
        // yaw goes on as a wrapped DELTA so even that cannot cross the seam.
        if (restoreRotation.get() && rotate.get() && mc.player != null && cameraOwned
                && AimSafety.restorable(mc.player.getYaw(), mc.player.getPitch(),
                                        lastMiningYaw, lastMiningPitch, AimSafety.RESTORE_MAX_DEG)) {
            mc.player.setYaw(SweepAimController.continuousYaw(mc.player.getYaw(), lastMiningYaw));
            mc.player.setPitch(AimSafety.sanitizePitch(lastMiningPitch, mc.player.getPitch()));
        }
        cameraOwned = false;
        if (failsafeLayer != null) failsafeLayer.reset();

        if (pathfinder != null) pathfinder.stop();
        // Cancel any in-flight off-thread search and stop accepting its result:
        // shutdown() bumps nothing but sets the stop flag and kills the worker;
        // nulling pathService makes applyPathResult drop a late mc.execute callback.
        if (pathService != null) {
            pathService.requestStop();
            pathService.shutdown();
            pathService = null;
        }
        if (pathExecutor != null) {
            pathExecutor.stop();
            pathExecutor.releaseAllKeys();
        }

        releaseAllKeys();
    }

    // =========================================================================
    // State Machine
    // =========================================================================

    private void setState(MinerState newState) {
        if (state == newState) return;
        exitState(state);
        state = newState;
        enterState(newState);
    }

    private void exitState(MinerState s) {
        switch (s) {
            case MINING -> {
                setAttackKeyPressed(false);
                attackKeyPressed = false;
                holdResetTimer = 0;
                isInResetPause = false;
                resetPauseTicks = 0;
                cadence.reset();
                tapCooldown = 0;
                breakTargetId = BreakCadenceController.NO_TARGET;
                breakTargetType = null;
                if (sweep != null) sweep.reset();
                priorityFocus.reset();
                if (miningRot != null) miningRot.clear();
                targetBlock = null;
            }
            case WALKING, RETURNING -> {
                if (pathExecutor != null) {
                    pathExecutor.stop();
                    pathExecutor.releaseAllKeys();
                }
                // Leaving a walking state: any in-flight route search is now for a
                // spot we no longer care about — cancel it so the worker bails.
                if (pathService != null) {
                    pathService.bumpGeneration();
                    pathService.requestStop();
                }
                // The cancelled search is abandoned; forget the target it was for
                // so re-entering WALKING issues a fresh one rather than treating
                // the stale request as still in flight.
                lastRequestedTarget = null;
                releaseAllKeys();
                pathCooldown = 0;
                // A committed ascent belongs to the walking state that drives it;
                // leaving WALKING for any reason abandons it rather than letting it
                // resume against a stale ledge on the next walk.
                ascentTarget = null;
                ascentDeadline = 0;
                if (s == MinerState.RETURNING) returnTarget = null;
            }
            default -> {}
        }
    }

    /**
     * Park the walk turn on the look we are leaving MINING with.
     *
     * <p>{@code driveRotation} is still true on the tick we hand over, and the
     * walk driver only gets a real heading once the route is live —
     * {@link #turnTowardWalk} runs behind an {@code isActive()} gate, and the
     * route search is off-thread, so the first frames of a walk have none. Those
     * frames still sampled the FOLLOW controller, which sits in REST and tracks
     * its target EXACTLY: it yanked the head onto {@code rotTarget}, i.e. the
     * mining aim left over from the last mining tick, in a single frame. Mid-glide
     * that is the whole remaining turn applied at once — the visible "head jerks"
     * when a short walking excursion interrupts a sweep (typically as the descent
     * depth cap flips the aim from straight down to forward).
     *
     * <p>So: re-anchor the controller on the live look and point its target at
     * that same look. REST then holds still until a real walk heading arrives,
     * and {@code followFrom} eases into it from where the head actually is.
     */
    private void parkWalkTurn() {
        if (mc.player == null || rot == null) return;
        rot.sync(mc.player.getYaw(), mc.player.getPitch());
        rotTargetYaw = mc.player.getYaw();
        rotTargetPitch = mc.player.getPitch();
    }

    private void enterState(MinerState s) {
        switch (s) {
            case MINING -> {
                emptyCandidateTicks = 0;
                cadence.reset();
                tapCooldown = 0;
                breakTargetId = BreakCadenceController.NO_TARGET;
                breakTargetType = null;
                if (mc.player != null) {
                    serverYaw = mc.player.getYaw();
                    serverPitch = mc.player.getPitch();
                    if (rot != null) rot.sync(serverYaw, serverPitch);
                }
                prevSweepTargetId = SweepAimController.NO_TARGET;
                if (miningRot != null) miningRot.clear();
                lastSweepFrameMs = Long.MIN_VALUE;
                sweepEndpointId = Long.MIN_VALUE;
                frontDrillId = Long.MIN_VALUE;
                sweepReaimNearest = false;
                sweepFaceValid = false; // re-seed the frozen sweep heading for this episode
                thinMassTicks = 0;
                mineStallTicks = 0;
                noBreakMiningTicks = 0;
                stallAnchor = null;
            }
            case WALKING -> {
                pathFailures = 0;
                initialBlocksInRange = 0;
                walkingStuckTicks = 0;
                progressDest = null;
                parkWalkTurn();
            }
            case RETURNING -> {
                pathFailures = 0;
                returnTarget = null;
                walkingStuckTicks = 0;
                progressDest = null;
                parkWalkTurn();
            }
            default -> {}
        }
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
        driveRotation = false;

        long notifyNow = nowMs();

        if (mc.player == null || mc.world == null) return;

        sessionStats.recordPosition(mc.player.getX(), mc.player.getY(), mc.player.getZ());
        pollNotifySources(notifyNow);

        // Observation mode: watch the player mine by hand, control nothing.
        if (debugObserveManual.get()) { observeManualMining(); return; }

        // The reactive layer runs BEFORE any decision, and before the screen gate
        // below: it has to keep its "where were we a tick ago" snapshot fresh even
        // while we are standing down, or the first tick after a GUI closes compares
        // against minutes-old state. A staff member can also rotate you while you
        // have a menu open, which is exactly when it must still be watching.
        long failsafeNow = nowMs();
        FailsafeType tripped = failsafeLayer == null ? null
            : failsafeLayer.tick(failsafeConfig(), failsafeNow);
        if (tripped != null) {
            boolean disabling = failsafe.get() && failsafeReaction.get() == FailsafeReaction.Disable;
            notify(NotifyEvent.of(NotifyKind.FAILSAFE,
                    "Failsafe: " + tripped.label(),
                    "Reaction: " + failsafeReaction.get())
                // A failsafe that ends the session outranks one that pauses it: the
                // first needs someone at the keyboard, the second recovers alone.
                .withSeverity(disabling ? Severity.CRITICAL : Severity.WARN)
                .withFields(sessionFields(failsafeNow)));
            if (disabling) {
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

        // A screen is open. Vanilla cannot turn the head or hold a key here — the
        // mouse is ungrabbed and no input is fed in — so anything we emit during
        // this window is a state the client provably cannot produce. Stand down
        // entirely; driveRotation is already false, so the frame handler lets go too.
        if (pauseOnScreen.get() && mc.currentScreen != null) {
            standDown();
            return;
        }

        if (mc.player.getAbilities().creativeMode) return;
        if (onlyPickaxe.get() && !isHoldingPickaxe()) return;

        // aimPointMemo/evalMemo persist across ticks (see field comments above);
        // invalidate them selectively rather than clearing every tick so a stable
        // mining sweep does near-zero raycasts. Every trigger below only ever
        // DROPS cache entries, never serves stale data as fresh, so a missed
        // invalidation is at worst one selection tick stale and self-corrects
        // via the next trigger or the periodic rescan in scanBlocks().

        // (a) player moved enough that reachability/aim points may have shifted
        Vec3d evalEye = mc.player.getEyePos();
        if (EvalInvalidation.eyeMoved(lastEvalEyePos, evalEye, EVAL_EYE_EPS)) {
            evalMemo.clear();
            aimPointMemo.clear();
            lastEvalEyePos = evalEye;
        }
        // (b) held tool changed -> break progress per tool changed
        net.minecraft.item.Item held = mc.player.getMainHandStack().getItem();
        if (held != lastHeldItem) { evalMemo.clear(); lastHeldItem = held; }
        // (c) the block we were breaking is now air -> its neighbourhood's occlusion/facts changed
        if (evalBreakWatch != null && mc.world.getBlockState(evalBreakWatch).isAir()) {
            invalidateAround(evalBreakWatch);
            // The break may have opened/changed terrain along the active walk route:
            // if it's within 1 block of any remaining waypoint, force a fresh search
            // on the next handlePathfinding call rather than waiting out pathCooldown
            // on a path that may now be stale or suboptimal.
            if (pathExecutor != null && pathExecutor.isActive()) {
                List<BlockPos> rem = pathExecutor.getRemainingPath();
                if (rem != null) {
                    for (BlockPos wp : rem) {
                        if (Math.abs(wp.getX() - evalBreakWatch.getX()) <= 1
                                && Math.abs(wp.getY() - evalBreakWatch.getY()) <= 1
                                && Math.abs(wp.getZ() - evalBreakWatch.getZ()) <= 1) {
                            brokeNearPath = true;
                            break;
                        }
                    }
                }
            }
            evalBreakWatch = null;
        }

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
            BlockPos w = BlockPos.fromLong(bpsWatchId);
            if (mc.world.getBlockState(w).isAir()) {
                brokeThisTick = true;
                sessionStats.recordBreak(nowMs());
                mineStallTicks = 0;
                noBreakMiningTicks = 0;
                sweepReaimNearest = false; // a real break means the stall is over
                if (diagnostics.get()) {
                    if (w.getY() < mc.player.getBlockPos().getY()) diagWinBrokeDown++;
                    else diagWinBrokeFlat++;
                }
            }
        }
        BlockPos crossNow = getCrosshairBlock();
        boolean attacking = mc.options != null && mc.options.attackKey.isPressed();
        long newWatchId = (attacking && crossNow != null && blocksToMineSet.contains(crossNow))
            ? crossNow.asLong() : Long.MIN_VALUE;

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
            BlockPos wp = BlockPos.fromLong(newWatchId);
            boolean belowFeet = wp.getY() < mc.player.getBlockPos().getY();
            int stuckLimit = Math.max(STUCK_BREAK_TICKS, evalAt(mc.player.getBlockPos(), wp).breakTicks * STUCK_BREAK_SLACK);
            if (++stuckWatchTicks >= stuckLimit && !belowFeet) {
                stuckBlocks.exclude(newWatchId);
                stuckWatchTicks = 0;
                sweepEndpointId = Long.MIN_VALUE; // force a fresh endpoint away from it
                frontDrillId = Long.MIN_VALUE;    // and drop any front-drill latch on it
                if (diagnostics.get()) diagWinStuckExcluded++;
            }
        } else {
            stuckWatchTicks = 0;
        }
        bpsWatchId = newWatchId;

        walkTargetTickValid = false;
        descendNowValid = false;
        stuckOverrideValid = false;

        int feetYNow = mc.player.getBlockPos().getY();
        if (cycleTopY == Integer.MIN_VALUE || feetYNow > cycleTopY) cycleTopY = feetYNow;

        // Periodic block scan (throttle the empty-area rescan off every-tick)
        scanTicks++;
        if (scanTicks >= SCAN_INTERVAL || (blocksToMine.isEmpty() && scanTicks >= EMPTY_SCAN_INTERVAL)) {
            scanBlocks();
            scanTicks = 0;
        }

        walkExclusions.tick();
        stuckBlocks.tick();
        if (walkExclusionClearCooldown > 0) walkExclusionClearCooldown--;

        // Handle layer progression
        if (useArea.get() && layerMining.get()) {
            handleLayerProgression();
        }

        // Priority check: should we be RETURNING?
        if (shouldReturn()) {
            if (state != MinerState.RETURNING) setState(MinerState.RETURNING);
            tickReturning();
            return;
        }

        // If we were returning but are now back inside, transition out
        if (state == MinerState.RETURNING) {
            setState(MinerState.IDLE);
        }

        // No blocks -> IDLE
        if (blocksToMine.isEmpty()) {
            if (state != MinerState.IDLE) setState(MinerState.IDLE);
            targetBlock = null;
            nextTarget = null;
            releaseCreepForward();
            return;
        }

        // Speed-first + anti-detection (see superminer-design-priority): in Sweep,
        // once ONLY scattered crumbs remain nearby (no viable dense cluster anywhere
        // in scan range), STOP entirely instead of grinding / spinning on the
        // leftovers — the tell-tale bot behaviour. A denser mass in range is still
        // walked to (that path is productive, not crumbs); this fires only when
        // there is nothing worth mining. Short hysteresis avoids stopping on a
        // one-tick scan blip; resumes automatically when a real mass reappears
        // (regen) or the player repositions.
        if (mineMode.get() == MineMode.Sweep && !(useArea.get() && layerMining.get())
                && sweepOnlyCrumbsLeft()) {
            if (++crumbStopTicks >= STRAGGLER_ABANDON_TICKS) {
                if (state != MinerState.IDLE) setState(MinerState.IDLE);
                targetBlock = null;
                nextTarget = null;
                releaseAllKeys();
                diagTick();
                return;
            }
        } else {
            crumbStopTicks = 0;
        }

        // State tick
        switch (state) {
            case IDLE -> tickIdle();
            case MINING -> tickMining();
            case WALKING -> tickWalking();
            case RETURNING -> tickReturning(); // fallthrough safety
        }

        // Watch the current mining target so the next tick's guard (c) can
        // detect the break and invalidate its neighbourhood. null is fine —
        // guard (c) no-ops on a null watch.
        evalBreakWatch = targetBlock;

        diagTick();
    }

    /**
     * Per-tick diagnostics accumulator; emits one chat summary per second while
     * {@code diagnostics} is on. All the fields it reads are only mutated behind
     * the same setting check, so this is a no-op (bar the state bookkeeping) when
     * off. The one line it prints is built to discriminate the flat-vs-dig-down
     * throughput gap: down/flat BPS split, eased head-turns per broken block,
     * crosshair-arrival stall ticks, MINING/WALKING/IDLE tick split + state
     * flips, walk-past-reachable count, and average in-range candidate count.
     */
    private void diagTick() {
        if (!diagnostics.get()) { diagLastState = state; return; }
        long now = nowMs();
        if (diagWinStartMs == 0) diagWinStartMs = now;

        switch (state) {
            case MINING -> diagWinMiningTicks++;
            case WALKING, RETURNING -> diagWinWalkingTicks++;
            case IDLE -> diagWinIdleTicks++;
        }
        if (diagLastState != null && diagLastState != state) diagWinStateFlips++;
        diagLastState = state;

        long elapsed = now - diagWinStartMs;
        if (elapsed < 1000) return;

        int broke = diagWinBrokeDown + diagWinBrokeFlat;
        double bps = broke * 1000.0 / elapsed;
        double easesPerBlock = broke > 0 ? (double) diagWinTransitions / broke : 0.0;
        double avgCand = diagWinMiningTicks > 0 ? (double) diagWinCandSum / diagWinMiningTicks : 0.0;
        int fwdPct = diagWinMiningTicks > 0 ? diagWinFwdTicks * 100 / diagWinMiningTicks : 0;
        int frontPct = diagWinMiningTicks > 0 ? diagWinFrontDrillTicks * 100 / diagWinMiningTicks : 0;
        // Depth-cap readout: "layers-below-top / cap" (d >= cap means the cap is
        // actively suppressing descent this window), or "off" when the cap does
        // not apply (area mode or disabled) so the log never shows a meaningless
        // depth for a cap that isn't governing.
        boolean capOn = !useArea.get() && maxDescentDepth.get() > 0;
        String depthStr = (capOn && cycleTopY != Integer.MIN_VALUE && mc.player != null)
            ? (cycleTopY - mc.player.getBlockPos().getY()) + "/" + maxDescentDepth.get()
            : "off";
        // Layer-ascent readout: successful climbs this window, then what the fork is
        // doing right now — "on" while a hop is committed, "cd" while cooling down
        // after one, "-" when it is free to fire — then the arming funnel
        // (evaluated / ledge found / mass qualified / roll passed). The funnel is
        // what makes a non-firing ascent diagnosable from one session: the stage
        // where the numbers stop is the gate that is starving it.
        String ascState = ascentTarget != null ? "on"
            : (nowMs() < ascentCooldownUntil ? "cd" : "-");
        ChatUtils.info("[SM diag %.1fs] %.1f BPS (down %d / flat %d) | eases/blk %.1f snap %d/%d | "
                + "stall %d | state M%d W%d I%d flips %d | fwd %d%% front %d%% reseed %d depth %s "
                + "asc %d/%s ev %d led %d mass %d roll %d | cand~%.1f | stuck %d/%d",
            elapsed / 1000.0, bps, diagWinBrokeDown, diagWinBrokeFlat, easesPerBlock,
            diagWinSnaps, diagWinTransitions,
            diagWinStallTicks, diagWinMiningTicks, diagWinWalkingTicks, diagWinIdleTicks,
            diagWinStateFlips, fwdPct, frontPct, diagWinReseeds, depthStr, diagWinAscents, ascState,
            diagWinAscEvals, diagWinAscLedges, diagWinAscMass, diagWinAscRolls,
            avgCand, diagWinStuckExcluded, stuckBlocks.size());

        diagWinStartMs = now;
        diagWinBrokeDown = diagWinBrokeFlat = 0;
        diagWinMiningTicks = diagWinWalkingTicks = diagWinIdleTicks = 0;
        diagWinStateFlips = diagWinStallTicks = diagWinTransitions = diagWinSnaps = 0;
        diagWinCandSum = diagWinWalkPastReachable = diagWinFwdTicks = 0;
        diagWinStuckExcluded = diagWinFrontDrillTicks = diagWinReseeds = diagWinAscents = 0;
        diagWinAscEvals = diagWinAscLedges = diagWinAscMass = diagWinAscRolls = 0;
    }

    /**
     * Observation mode: SuperMiner controls nothing; it just measures the player
     * mining by hand and prints one line/second so the manual technique (that
     * hits ~20 BPS) can be captured and compared to the bot. Tracks: blocks/sec
     * (a block the crosshair was on last tick that is now air), attack-key hold %
     * (is LMB held continuously?), head turn speed (deg/s the player sweeps),
     * walk %, and crosshair-on-block %.
     */
    private void observeManualMining() {
        if (mc.options == null) return;
        long now = nowMs();
        if (obsWinStartMs == 0) {
            obsWinStartMs = now;
            obsLastYaw = mc.player.getYaw();
            obsLastPitch = mc.player.getPitch();
            obsHaveLast = true;
        }
        obsTicks++;
        if (mc.options.attackKey.isPressed()) obsAttackHeldTicks++;
        if (isPlayerMoving()) obsMovingTicks++;

        // Head sweep speed from the player's real look.
        float y = mc.player.getYaw(), p = mc.player.getPitch();
        if (obsHaveLast) {
            float dy = MathHelper.wrapDegrees(y - obsLastYaw);
            float dp = p - obsLastPitch;
            obsHeadTravelDeg += Math.hypot(dy, dp);
        }
        obsLastYaw = y;
        obsLastPitch = p;
        obsHaveLast = true;

        // The block the player's crosshair (vanilla pick) rests on, and breaks.
        BlockPos cross = null;
        if (mc.crosshairTarget != null && mc.crosshairTarget.getType() == HitResult.Type.BLOCK) {
            cross = ((BlockHitResult) mc.crosshairTarget).getBlockPos();
            obsOnBlockTicks++;
        }
        if (obsLastCrosshair != null && !obsLastCrosshair.equals(cross)
                && mc.world.getBlockState(obsLastCrosshair).isAir()) {
            obsBroke++;
        }
        obsLastCrosshair = cross;

        long elapsed = now - obsWinStartMs;
        if (elapsed < 1000) return;

        double bps = obsBroke * 1000.0 / elapsed;
        double headDegPerSec = obsHeadTravelDeg * 1000.0 / elapsed;
        int held = obsTicks > 0 ? obsAttackHeldTicks * 100 / obsTicks : 0;
        int moving = obsTicks > 0 ? obsMovingTicks * 100 / obsTicks : 0;
        int onBlock = obsTicks > 0 ? obsOnBlockTicks * 100 / obsTicks : 0;
        ChatUtils.info("[SM observe %.1fs] YOU: %.1f BPS | attack-held %d%% | head %.0f deg/s | "
                + "moving %d%% | crosshair-on-block %d%% | ticks %d",
            elapsed / 1000.0, bps, held, headDegPerSec, moving, onBlock, obsTicks);

        obsWinStartMs = now;
        obsTicks = obsAttackHeldTicks = obsMovingTicks = obsOnBlockTicks = 0;
        obsBroke = 0;
        obsHeadTravelDeg = 0;
    }

    /** Drops both cross-tick memos for every block in the (2r+1)^3 cube around p. */
    private void invalidateAround(BlockPos p) {
        for (long k : EvalInvalidation.neighborhoodKeys(p, 1)) {
            evalMemo.remove(k);
            aimPointMemo.remove(k);
        }
    }

    // =========================================================================
    // State: IDLE
    // =========================================================================

    private void tickIdle() {
        // Mine the reachable clutter in front of us by default. Walk off to a
        // denser mass only when it is close enough to be worth approaching
        // (within the trek gate) or already snug (near/local mass) — a far
        // dense cluster must not strand the player next to mineable blocks it
        // can never reach. See mineBeatsWalk / MineVsWalkPolicy.
        BlockPos reachable = findBestReachableBlock();
        BlockPos walkTarget = findWalkTarget();
        if (mineBeatsWalk(reachable, walkTarget) && hasMineableCandidate()) {
            setState(MinerState.MINING);
            tickMining();
            return;
        }

        // Nothing worth mining here (or nothing reachable) - walk to the mass.
        // If every candidate is excluded as unworkable, stand still instead
        // of flapping states; exclusions expire, so this retries on its own.
        if (walkTarget != null) {
            setState(MinerState.WALKING);
            tickWalking();
        } else {
            releaseCreepForward();
        }
    }

    /** The "snug against the mass" distance: close enough that a full-range
     *  sweep from here buries the range sphere in the mass and clears a big
     *  chunk, instead of scraping the nearest face at the edge of reach. */
    private double nearMassGate() {
        return Math.max(2.5, range.get() * 0.6);
    }

    /** Close enough to the walk target that a mining sweep from here covers
     *  its surroundings, not just its nearest face at the edge of range. */
    private boolean isNearMass(BlockPos target) {
        if (mc.player == null) return true;
        double gate = nearMassGate();
        return mc.player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(target)) <= gate * gate;
    }

    /**
     * Whether floor blocks (below the feet) may be mined right now — a far
     * elevated walk target is not a reason to refuse the floor underfoot.
     * @see DigDownPolicy
     */
    private boolean floorMiningAllowed(BlockPos walkTarget) {
        if (mc.player == null) return true;
        // Layer done → descend overrides the top-down veto: the floor underfoot
        // IS the work now, so hasLocalMass/mineBeatsWalk must count it (else a
        // near upper crumb chosen as the walk target would keep vetoing the
        // floor and the descent never enters MINING).
        if (descendNow()) return true;
        double gate = nearMassGate();
        double distSq = walkTarget == null ? 0.0
            : mc.player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(walkTarget));
        return DigDownPolicy.allowed(
            mc.player.getBlockPos().getY(),
            walkTarget != null,
            walkTarget == null ? 0 : walkTarget.getY(),
            distSq,
            gate * gate);
    }

    /**
     * Enough reachable blocks in reach that sweeping right here beats walking
     * somewhere denser. While a NEAR at-or-above walk target remains, floor
     * blocks don't count toward the mass — digging below the feet is a
     * one-way trip and must not hold the player back from stepping onto the
     * adjacent upper mass. But when the remaining walkable work is itself
     * below the feet (standing on top of a flat mass, layer descent) or the
     * denser mass is too far to be stranded from, the row underfoot IS the
     * local mass: dig down where you stand instead of trekking to a distant
     * exposed edge. See {@link DigDownPolicy}.
     */
    private boolean hasLocalMass(BlockPos walkTarget) {
        if (mc.player == null || mc.world == null) return false;

        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        // Count only blocks within the snug gate, not the full mining range: a
        // mass clipping the far edge of reach while walking forward must not
        // trip MINING. Doing so mined the leading crescent, walked a hair, and
        // mined the next crescent — the nibbling that wastes an approach. When
        // this fires the player is genuinely on/against the mass, so the
        // full-range sweep that follows clears a big chunk in one pass.
        double gate = nearMassGate();
        double gateSq = gate * gate;
        boolean digDown = floorMiningAllowed(walkTarget);
        int minCountedY = playerPos.getY() - (digDown ? 1 : 0);
        int found = 0;

        for (BlockPos pos : blocksToMine) {
            if (pos.getY() < minCountedY) continue;
            Vec3d blockCenter = Vec3d.ofCenter(pos);
            if (eyePos.squaredDistanceTo(blockCenter) > gateSq) continue;

            BlockEval e = evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0) continue;
            if (!e.accessible) continue;
            if (!reachableFromEye(pos)) continue;

            if (++found >= LOCAL_MASS_MIN) return true;
        }
        return false;
    }

    /**
     * Sweep "layer done → descend" decision, memoized per tick. See
     * {@link LayerDescentPolicy}: once the reachable at-or-above-feet blocks in
     * range have thinned to a scatter while a solid floor mass sits underfoot,
     * the two block selectors ({@link #collectAimCandidates},
     * {@link #findBestReachableBlock}) drop the far upper crumbs so the miner
     * digs straight down instead of trekking the layer picking them off.
     */
    private boolean descendNow() {
        if (descendNowValid) return descendNowTick;
        descendNowTick = computeDescendNow();
        descendNowValid = true;
        return descendNowTick;
    }

    /** Any still-mineable in-list block above the cap Y — the escape-valve input
     *  for the descent depth cap. blocksToMine is the current scan set; early-out
     *  on the first qualifying block. */
    private boolean bandHasMass(int capY) {
        for (BlockPos pos : blocksToMine) {
            if (pos.getY() > capY) return true;
        }
        return false;
    }

    /**
     * The best standable ledge exactly one block above the feet among the eight
     * horizontal neighbours, or null when none qualifies.
     *
     * <p>"Standable" is {@code isSafeToStandAt} at {@code (nx, feetY + 1, nz)}:
     * two blocks of clearance with solid ground below. Because the candidate sits
     * at {@code feetY + 1}, that solid ground <em>is</em> the step-up block, so no
     * separate step check is needed.
     *
     * <p>Candidates are ranked by how much wanted mass standing there would put in
     * reach ({@link #ascentUpperMass}); ties keep the first, so the choice is
     * deterministic. The {@code cycleTopY} ceiling is applied here as well as in
     * {@link AscentPolicy}, so a candidate above it never even gets counted.
     */
    private BlockPos findAscentLedge() {
        if (mc.player == null || mc.world == null) return null;
        if (cycleTopY == Integer.MIN_VALUE) return null;   // unanchored: fail closed

        BlockPos feet = mc.player.getBlockPos();
        int ledgeY = feet.getY() + 1;
        if (ledgeY > cycleTopY) return null;               // ceiling

        BlockPos best = null;
        int bestMass = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                BlockPos ledge = new BlockPos(feet.getX() + dx, ledgeY, feet.getZ() + dz);
                if (!ru.smole.addon.pathfinder.MovementHelper.isSafeToStandAt(mc.world, ledge)) continue;
                // Diagonals only: a standable corner ledge with both orthogonal
                // cells blocked cannot be walked into — the body would wedge and
                // burn the whole deadline jumping at a corner, then re-arm on the
                // same ledge a moment later. The step-up travels through the
                // orthogonal cells at the LEDGE's Y, not the feet's, so the check
                // is made there. (MovementHelper.canWalkTo has exactly this corner
                // test but probes the sides at from.getY(), i.e. feet level and one
                // above — the wrong pair of cells for a +1 step — so it is not
                // reused here.)
                if (dx != 0 && dz != 0) {
                    BlockPos sideX = new BlockPos(feet.getX() + dx, ledgeY, feet.getZ());
                    BlockPos sideZ = new BlockPos(feet.getX(), ledgeY, feet.getZ() + dz);
                    // canFitAt, not canWalkThrough: the latter tests only the body
                    // cell, so a side that is clear at ledgeY but solid at
                    // ledgeY + 1 would pass — exactly the head-clip case cited below
                    // as the reason canWalkTo's own (body+head) corner test is not
                    // reused as-is. canFitAt is that same body+head pair, just
                    // probed at the ledge's Y instead of the feet's.
                    if (!ru.smole.addon.pathfinder.MovementHelper.canFitAt(mc.world, sideX)
                            && !ru.smole.addon.pathfinder.MovementHelper.canFitAt(mc.world, sideZ)) {
                        continue;
                    }
                }
                int mass = ascentUpperMass(ledge);
                if (mass > bestMass) {
                    bestMass = mass;
                    best = ledge;
                }
            }
        }
        return best;
    }

    /**
     * Layer ascent: roll for a ONE-layer hop onto an adjacent standable ledge
     * (see {@link AscentPolicy}).
     *
     * <p>This used to fire only where {@link #descendNow()} said "this layer is
     * spent", which made a BPS cost impossible by construction. It also made the
     * feature impossible: that gate wants the reachable at-or-above-feet blocks
     * down to three, and a miner on a real face keeps thirty-plus in range, so it
     * never once became true in a measured session. Throughput is now protected by
     * the mass comparison below instead — a hop must put strictly more of the mass
     * above the ledge in reach than standing still already does.
     *
     * <p>Free-Sweep only. {@code descendNow()} used to supply the mode gate for
     * free (it is Sweep-only itself); with it gone the mode must be checked here,
     * or the fork would leak into Adaptive/Hold/Click.
     *
     * @return true when a hop was armed and this tick was handed to
     *         {@link #tickWalking()}; the caller must return immediately.
     */
    private boolean maybeArmAscent() {
        if (ascentTarget != null) return false;                    // already climbing
        if (ascendChance.get() <= 0) return false;                 // feature off
        if (mineMode.get() != MineMode.Sweep) return false;        // see javadoc
        if (useArea.get() || !allowJump.get()) return false;
        if (mc.player == null || mc.world == null) return false;

        long now = nowMs();
        if (now < ascentCooldownUntil) return false;

        boolean diag = diagnostics.get();
        if (diag) diagWinAscEvals++;

        BlockPos ledge = findAscentLedge();
        if (ledge != null && diag) diagWinAscLedges++;

        // One population (wanted blocks at or above the ledge's feet Y), two
        // vantage points: what the hop would put in reach against what already is.
        // Uncapped deliberately — ASCENT_RANK_CAP saturates both counts in a dense
        // mine, and a comparison of two saturated counts is vacuous, which is the
        // same shape of bug as the descendNow() gate this replaced. Costs one pass
        // over the scan set per vantage point, and every rejection below stamps
        // ASCENT_RETRY_MS, so it runs at most once per 1.5s.
        int ledgeMass = 0, hereMass = 0;
        if (ledge != null) {
            ledgeMass = upperMassFrom(ledge, ledge.getY(), Integer.MAX_VALUE);
            hereMass = upperMassFrom(mc.player.getBlockPos(), ledge.getY(), Integer.MAX_VALUE);
        }
        if (diag && ledge != null
                && AscentPolicy.massQualifies(ledgeMass, hereMass, ASCENT_MIN_UPPER_MASS)) {
            diagWinAscMass++;
        }

        boolean ascend = AscentPolicy.shouldAscend(
            ledge != null,
            ledgeMass, hereMass, ASCENT_MIN_UPPER_MASS,
            ledge == null ? 0 : ledge.getY(),
            cycleTopY,
            true,                                                  // cooldown checked above
            ThreadLocalRandom.current().nextInt(100),
            ascendChance.get());
        if (ascend && diag) diagWinAscRolls++;

        if (!ascend) {
            // Rejected: back off briefly so this is not re-evaluated every tick.
            // Nothing else changes — mining carries on exactly as it would have.
            ascentCooldownUntil = now + ASCENT_RETRY_MS;
            return false;
        }

        ascentTarget = ledge;
        ascentDeadline = ASCENT_DEADLINE_TICKS;
        // Anything that already read descendNow() this tick holds a value computed
        // before the hop was committed; computeDescendNow now answers false on the
        // ascentTarget guard, so drop the memo and make later readers recompute.
        descendNowValid = false;
        releaseCreepForward();
        targetBlock = null;
        setState(MinerState.WALKING);
        tickWalking();
        return true;
    }

    /** Wanted blocks at or above {@code ledge} in reach from standing on it, capped
     *  at {@link #ASCENT_RANK_CAP} — the cheap ranking key for
     *  {@link #findAscentLedge}. The cap keeps the ranking pass bounded on a dense
     *  scan set; the arming comparison in {@link #maybeArmAscent} deliberately does
     *  NOT use it, since a cap that both sides hit makes a comparison meaningless. */
    private int ascentUpperMass(BlockPos ledge) {
        return upperMassFrom(ledge, ledge.getY(), ASCENT_RANK_CAP);
    }

    /**
     * Wanted blocks at or above {@code floorY} that an eye standing on
     * {@code stand} would have in mining range, counted up to {@code cap}.
     *
     * <p>Eye height is {@code stand.getY() + 1.62} over the block centre, the same
     * stand-spot eye probe {@link #findMiningPosition} uses. Both vantage points of
     * the arming comparison are modelled this way rather than reading the player's
     * live eye for one of them: the two counts only mean something against each
     * other if they are measured identically.
     */
    private int upperMassFrom(BlockPos stand, int floorY, int cap) {
        double rangeSq = range.get() * range.get();
        double eyeX = stand.getX() + 0.5, eyeY = stand.getY() + 1.62, eyeZ = stand.getZ() + 0.5;
        int mass = 0;
        for (BlockPos pos : blocksToMine) {
            double dx = pos.getX() + 0.5 - eyeX;
            double dy = pos.getY() + 0.5 - eyeY;
            double dz = pos.getZ() + 0.5 - eyeZ;
            if (!AscentPolicy.countsAsUpperMass(pos.getY(), floorY,
                    dx * dx + dy * dy + dz * dz, rangeSq)) continue;
            if (++mass >= cap) break;
        }
        return mass;
    }

    /**
     * Drive a committed one-layer hop onto {@link #ascentTarget}.
     *
     * <p>Returns true when this tick was fully handled. False means the ascent just
     * ended — arrived, expired, or the ledge is gone — and the caller should fall
     * through to the normal walking body, which then re-decides MINING vs WALKING
     * vs IDLE from the new elevation with the existing rules.
     *
     * <p>Deliberately <em>not</em> {@link #moveToward}: its obstacle branch releases
     * forwardKey and strafes sideways the moment {@code horizontalCollision} goes
     * true — which is exactly when the body touches the ledge — so the bot would
     * slide along the face instead of climbing it.
     */
    private boolean tickAscentHop() {
        if (mc.player == null || mc.world == null || mc.options == null) {
            // Same exit as the two real ones, cooldown included. A bare clear here
            // leaves the fork immediately re-armable, and the arm path re-enters
            // this method in the same tick (maybeArmAscent -> tickWalking ->
            // tickAscentHop -> ... -> tickMining -> maybeArmAscent), which with no
            // cooldown to break it is unbounded mutual recursion.
            endAscent(ASCENT_RETRY_MS);
            return false;
        }

        double dx = ascentTarget.getX() + 0.5 - mc.player.getX();
        double dz = ascentTarget.getZ() + 0.5 - mc.player.getZ();
        double horizSq = dx * dx + dz * dz;

        // Arrived: STANDING at (or above) the ledge level, over its column. On the
        // ground is part of it — crossing the ledge's Y mid-jump is not a landing,
        // and counting it would stamp the long success cooldown (and the diag
        // counter) for a hop that may still fall short.
        if (mc.player.getBlockPos().getY() >= ascentTarget.getY() && horizSq < 0.36
                && mc.player.isOnGround()) {
            if (diagnostics.get()) diagWinAscents++;
            // Work the new layer for a beat before the floor unlocks again; see
            // ASCENT_SETTLE_MS. Arrival only — an abandoned hop earned no settle.
            ascentSettleUntil = nowMs() + ASCENT_SETTLE_MS;
            endAscent(ASCENT_COOLDOWN_MS);
            return false;
        }

        // Timed out, the ledge was mined / changed under us, or we are nowhere near
        // it any more: hand back to the normal walk path rather than mashing forward
        // at a spot that is gone. The distance bound catches a target that went stale
        // while the module was standing down mid-hop (a failsafe pause, a GUI). This
        // is player-centre to ledge-centre, squared — NOT block-to-block — and a
        // legitimate arm can already measure ~4.5 at arming time (the player standing
        // in the far corner of their own block, diagonal ledge). It is a staleness
        // bound, not a geometry bound: 6.25 still catches teleport-scale
        // displacement while never clipping a legitimate arm.
        if (--ascentDeadline <= 0
                || horizSq > 6.25
                || !ru.smole.addon.pathfinder.MovementHelper.isSafeToStandAt(mc.world, ascentTarget)) {
            endAscent(ASCENT_RETRY_MS);
            return false;
        }

        float targetYaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
        turnTowardWalk(targetYaw, WalkMath.computeWalkPitch(
            mc.player.getEyeY(), ascentTarget.getY() + 1.0, Math.sqrt(horizSq)));

        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        mc.options.sprintKey.setPressed(false);
        // Sneak would refuse to walk off the current edge, which is half of a hop.
        mc.options.sneakKey.setPressed(false);

        // Face first, then walk into the ledge with jump held. No strafe.
        // Jump ONLY while the feet are still below the ledge: once at its level the
        // climb is done and only the walk to the centre remains (the hitbox lets the
        // player stand ~0.8 from a block centre, i.e. outside the 0.6 arrival ring,
        // so a jump here is both useless and harmful). A vanilla jump is 1.25 blocks,
        // so its apex floors to feet+1 and would raise cycleTopY by one for the rest
        // of the cycle, permanently widening the max-descent-depth band.
        boolean facing = WalkMath.facingHeading(mc.player.getYaw(), targetYaw, 30f);
        boolean belowLedge = mc.player.getBlockPos().getY() < ascentTarget.getY();
        mc.options.forwardKey.setPressed(facing);
        mc.options.jumpKey.setPressed(facing && belowLedge && mc.player.isOnGround());
        return true;
    }

    /** End a committed ascent, release its keys and start the given cooldown. */
    private void endAscent(long cooldownMs) {
        ascentTarget = null;
        ascentDeadline = 0;
        ascentCooldownUntil = nowMs() + cooldownMs;
        if (mc.options != null) {
            mc.options.forwardKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
        }
    }

    private boolean computeDescendNow() {
        if (mineMode.get() != MineMode.Sweep) return false;
        if (mc.player == null || mc.world == null || blocksToMine.isEmpty()) return false;

        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        double rangeSq = range.get() * range.get();

        // Depth cap (free-Sweep top-band strip-mining): refuse to dig below the
        // allowed band while it still has workable mass above the cap. The
        // existing top-down selectors then mine the walls/upper mass instead of
        // the floor, so no extra mining code is needed. Escape valve: an empty
        // band lets descent proceed rather than lock up. See DescentDepthPolicy.
        if (!useArea.get() && maxDescentDepth.get() > 0) {
            int capY = cycleTopY - maxDescentDepth.get();
            if (DescentDepthPolicy.capped(playerPos.getY(), cycleTopY, maxDescentDepth.get(),
                    bandHasMass(capY))) {
                return false;
            }
        }

        // A committed layer hop replaces this descent: stop eating the floor so the
        // ledge we are about to stand on does not get mined out from under the plan.
        // Placed AFTER the depth cap deliberately — the cap keeps absolute priority,
        // and when it is suppressing descent this fork is never reached anyway.
        if (ascentTarget != null) return false;

        // Just landed on a ledge: give the new layer a beat before the floor
        // unlocks, or the bot digs straight back down through the block it just
        // climbed onto (see ASCENT_SETTLE_MS). Also after the depth cap, for the
        // same reason as the guard above. Only a completed hop ever stamps this,
        // so it is inert wherever the ascent cannot arm.
        if (nowMs() < ascentSettleUntil) return false;

        // Thin upper layer? Only reachable at/above-feet blocks count (occluded /
        // behind-a-wall blocks are not "this layer"). Early-out past the threshold
        // so a full layer costs only a handful of reach checks.
        //
        // A wider "workable a short reposition away" count was tried (2026-07-09,
        // descend-nearby-radius/max) to stop descending while blocks still sat up
        // top. It counted surface-exposed at/above-feet blocks over range*2 with NO
        // reach/LOS gate — which in a solid area box (use-area, layer-mining off)
        // is ALWAYS far more than the cap, so descendNow() could never fire, the
        // floor never unlocked, and the miner ground the top of the box forever
        // instead of digging down (the "circles the first layer breaking air" bug).
        // Reverted: descent keys only off the immediately-reachable upper set.
        int upperReachable = 0;
        for (BlockPos pos : blocksToMine) {
            if (pos.getY() < playerPos.getY()) continue;
            if (eyePos.squaredDistanceTo(Vec3d.ofCenter(pos)) > rangeSq) continue;
            BlockEval e = evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0 || e.breakDelta <= 0f) continue;
            if (!e.accessible || !reachableFromEye(pos)) continue;
            if (++upperReachable > DESCEND_UPPER_THIN_MAX) return false;
        }

        // Solid floor to descend into? Count only the SOLID, MINEABLE, VERTICALLY
        // CONTIGUOUS column directly under the feet — never a cylinder of loose
        // below-feet blocks. Contiguity IS the safety guarantee: every block mined
        // drops the player onto the next solid one, so descent can never breach a
        // thin crust over a cave / void / lava (an adversarial-review finding: the
        // old cylinder count would dig the floor out from under the player over a
        // drop). The column ends at the first air / fluid / non-mineable block,
        // leaving a solid buffer of unmined blocks above any hazard. Re-evaluated
        // at the live feet position each tick, so a horizontal creep onto unsafe
        // footing turns descent straight back off.
        int floorMass = 0;
        BlockPos.Mutable m = new BlockPos.Mutable();
        for (int depth = 1; depth <= DESCEND_FLOOR_SOLID_MIN; depth++) {
            m.set(playerPos.getX(), playerPos.getY() - depth, playerPos.getZ());
            if (!blocksToMineSet.contains(m)) break;
            BlockState bs = mc.world.getBlockState(m);
            if (bs.isAir() || !bs.getFluidState().isEmpty()
                    || bs.getHardness(mc.world, m) < 0) break;
            floorMass++;
        }

        return LayerDescentPolicy.descendNow(
            upperReachable, floorMass, DESCEND_UPPER_THIN_MAX, DESCEND_FLOOR_SOLID_MIN);
    }

    /**
     * Whether a stuck-excluded block should be skipped by the selectors. Normally
     * yes — but the last-resort valve overrides it: if EVERY in-range breakable
     * block is stuck-excluded there is nothing else to do, so we grind the stubborn
     * one rather than idling at 0 BPS (the user's "hopeless situation" clause).
     */
    private boolean isStuckSkipped(BlockPos pos) {
        return !stuckOverride() && stuckBlocks.isExcluded(pos.asLong());
    }

    /** Per-tick memo: are ALL in-range breakable candidates stuck-excluded? */
    private boolean stuckOverride() {
        if (stuckOverrideValid) return stuckOverrideTick;
        stuckOverrideTick = computeStuckOverride();
        stuckOverrideValid = true;
        return stuckOverrideTick;
    }

    private boolean computeStuckOverride() {
        if (mc.player == null || mc.world == null || stuckBlocks.size() == 0) return false;
        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        double rangeSq = range.get() * range.get();
        boolean sawExcluded = false;
        for (BlockPos pos : blocksToMine) {
            if (eyePos.squaredDistanceTo(Vec3d.ofCenter(pos)) > rangeSq) continue;
            BlockEval e = evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0 || e.breakDelta <= 0f || !e.accessible) continue;
            if (visibleAimPoint(pos) == null) continue;
            if (stuckBlocks.isExcluded(pos.asLong())) { sawExcluded = true; continue; }
            return false; // a real, breakable, non-excluded candidate exists → no override
        }
        return sawExcluded; // only stuck-excluded candidates remain → grind one anyway
    }

    /**
     * Whether to MINE the reachable block now instead of WALKING to the denser
     * walk-target mass. Applied identically at the IDLE and WALKING decision
     * points. Nearest-first: an at-or-above reachable block always mines here.
     * See {@link MineVsWalkPolicy}.
     */
    private boolean mineBeatsWalk(BlockPos reachable, BlockPos walkTarget) {
        if (reachable == null || mc.player == null) return false;
        if (walkTarget == null) return true;
        boolean upper = reachable.getY() >= mc.player.getBlockPos().getY();
        if (upper) {
            // Non-Sweep: strict nearest-first — any at/above block is mined before
            // trekking (skip the pricey mass passes). Sweep is speed-first: a thin
            // scatter of leftovers is NOT worth grinding when a genuine denser mass
            // is worth walking to (sweeping a solid face is ~20 BPS, picking off
            // scattered blocks is far slower). So for Sweep, only mine an upper
            // block in place when the local mass is dense (near/local) OR there is
            // no real mass elsewhere to prefer (!walkTargetViable). This same
            // decision, applied at the WALKING re-entry gate, is what stops the
            // abandoned stragglers from snapping the state straight back to MINING.
            if (mineMode.get() != MineMode.Sweep) return true;
            boolean near = isNearMass(walkTarget);
            boolean local = !near && hasLocalMass(walkTarget);
            if (near || local || !walkTargetViable) return true;
            if (diagnostics.get()) diagWinWalkPastReachable++;
            return false;
        }
        // Floor-only: defer to the near/local mass (dig-down) decision so a lone
        // floor block does not bore a shaft straight down.
        boolean near = isNearMass(walkTarget);
        boolean local = !near && hasLocalMass(walkTarget); // hasLocalMass is the pricey pass
        boolean mine = MineVsWalkPolicy.mineInPlace(true, false, true, near, local);
        // Diag: a reachable (floor-only) block was present but we chose to WALK to
        // the denser mass instead of mining it — the "goes to farther blocks" case.
        if (diagnostics.get() && !mine) diagWinWalkPastReachable++;
        return mine;
    }

    /**
     * Sweep speed-first stop condition: true when no viable dense mass exists
     * anywhere in scan range — only scattered crumbs are left. {@code walkTargetViable}
     * (set in {@link #scanWalkTarget}: a cluster &gt;= MIN_VIABLE was found) is
     * refreshed by the {@link #findWalkTarget()} call. When a real mass IS present
     * the bot walks to it instead of stopping, so this only reports "nothing worth
     * mining" — the cue to stand down rather than grind/spin the leftovers.
     */
    private boolean sweepOnlyCrumbsLeft() {
        findWalkTarget();                 // refresh walkTargetViable for this tick
        if (walkTargetViable) return false;   // a real distant mass to WALK to
        // No viable distant mass — but only STOP if there is also barely anything
        // mineable nearby. A floor to dig straight down into, or an occluded /
        // stall-excluded pocket, is NOT a viable WALK target yet still real work:
        // stopping there was stranding layer descent ("mined 3 layers then stuck").
        return nearbyMineableCount() < CRUMB_STOP_MIN;
    }

    /** Count of still-mineable blocks within range*1.5 of the eye, direction- and
     *  exclusion-agnostic, capped at {@link #CRUMB_STOP_MIN} (early-out). Tells
     *  "a few scattered crumbs" (stop) from "a real mass, incl. a floor below or a
     *  pocket we can't currently walk-target" (keep working). */
    private int nearbyMineableCount() {
        if (mc.player == null) return 0;
        Vec3d eye = mc.player.getEyePos();
        double r = range.get() * 1.5;
        double rSq = r * r;
        int n = 0;
        for (BlockPos pos : blocksToMine) {
            if (eye.squaredDistanceTo(Vec3d.ofCenter(pos)) <= rSq && ++n >= CRUMB_STOP_MIN) {
                return n;
            }
        }
        return n;
    }

    // =========================================================================
    // State: MINING
    // =========================================================================

    private void tickMining() {
        if (mc.player == null || mc.world == null) return;

        List<SweepAimController.Candidate> candidates = collectAimCandidates();

        if (candidates.isEmpty()) {
            // No face to eat into this tick — stop creeping (the sweep resumes
            // pressing forward once a wanted block is back in front).
            releaseCreepForward();
            // A 1-tick raycast flicker must not thrash the state machine:
            // each MINING exit releases the attack key and resets vanilla
            // break progress. Hold the state (and LMB) briefly.
            if (++emptyCandidateTicks < EMPTY_CANDIDATE_GRACE) {
                if (mineMode.get() != MineMode.Click) {
                    mineBlockHold(!(pauseMiningWhileMoving.get() && isPlayerMoving()));
                }
                return;
            }
            targetBlock = null;
            if (blocksToMine.isEmpty()) {
                setState(MinerState.IDLE);
            } else {
                setState(MinerState.WALKING);
            }
            return;
        }
        emptyCandidateTicks = 0;
        if (diagnostics.get()) diagWinCandSum += candidates.size();

        // Pause-while-moving pauses only the breaking, not the aiming: the head
        // keeps smoothly tracking the target (no hand-back to manual, no snap on
        // resume). LMB still never fires while moving (the anti-cheat intent).
        // The sweep is told not to accrue its "stuck" budget while paused
        // (accrueStuck = !breakPaused) so a block the head rests on during the
        // walk is not burned as unmineable.
        boolean breakPaused = pauseMiningWhileMoving.get() && isPlayerMoving();

        // Sweep mode: a fully separate, constant-velocity head drive (see
        // tickSweepMining) that never dwells on a single target — the max-
        // throughput path. Self-contained (aim + break + sneak), so it returns
        // before the per-block eased-selection machinery below.
        if (mineMode.get() == MineMode.Sweep && rotate.get()) {
            // Stall watchdog: a wedge = creeping/aiming but neither breaking (the
            // onTick crosshair-break check resets mineStallTicks) nor advancing.
            // The classic case: the creep mashes the body against a non-mineable /
            // occluding surface, the crosshair pins on a non-wanted block, the
            // whitelist gate holds LMB up, and it sits at 0 BPS forever. Reset the
            // counter on real forward progress so approach/active mining never trip
            // it; once genuinely wedged, un-stick: stop creeping, exclude the spot
            // briefly (so we don't re-wedge), and walk elsewhere (crumbs-stop / the
            // walk path decide the rest).
            Vec3d ppos = mc.player.getEyePos();
            if (stallAnchor == null || ppos.squaredDistanceTo(stallAnchor) > STALL_MOVE_EPS_SQ) {
                stallAnchor = ppos;
                mineStallTicks = 0;
            } else {
                mineStallTicks++;
            }
            // Break-based watchdog (motion-agnostic): a head that keeps sliding
            // while breaking nothing (creep boring into an occluded/empty pocket)
            // never trips the movement watchdog. Count zero-break MINING ticks and
            // unstick on the same path. Paused-while-moving does not count (we are
            // not trying to break then).
            if (breakPaused) noBreakMiningTicks = 0; else noBreakMiningTicks++;
            // Cheaper-than-walking re-aim: a frozen sweepFaceYaw goes stale as the
            // sweep+creep bore the corridor forward (face points into the dug pocket,
            // mass has shifted to the side → glide crosses air/rim → 0 breaks). Every
            // NO_BREAK_RESEED_TICKS of the stall, re-seed the face from the current
            // candidate centroid + drop the endpoint/latch so the next pick re-anchors
            // to the remaining mass. Stays MINING; the walk-away below is the backstop
            // if even re-aiming finds nothing.
            if (noBreakMiningTicks > 0 && noBreakMiningTicks < NO_BREAK_STALL_TICKS
                    && noBreakMiningTicks % NO_BREAK_RESEED_TICKS == 0) {
                sweepFaceValid = false;
                sweepEndpointId = Long.MIN_VALUE;
                frontDrillId = Long.MIN_VALUE;
                // Snap the re-aim to the NEAREST block (smallest head turn) instead
                // of re-gliding to a far endpoint across the same dug-out gap: the
                // closest block is almost always a solid tunnel wall right there, so
                // it breaks in ~1 tick and ends the stall instantly rather than over
                // several more no-break glide ticks.
                sweepReaimNearest = true;
                if (diagnostics.get()) diagWinReseeds++;
            }
            if (mineStallTicks >= MINING_STALL_TICKS || noBreakMiningTicks >= NO_BREAK_STALL_TICKS) {
                mineStallTicks = 0;
                noBreakMiningTicks = 0;
                stallAnchor = null;
                releaseCreepForward();
                // Exclude only an at/above-feet wedge (a wall face). NEVER exclude
                // a below-feet wedge: that is the floor we descend into, and
                // excluding it would strand the dig-down (the "stuck, needed to go
                // lower" case). A dig-down rarely wedges anyway (descent = movement
                // resets the watchdog), so this just walks off without abandoning
                // the column.
                BlockPos wedged = findBestReachableBlock();
                if (wedged != null && wedged.getY() >= mc.player.getBlockPos().getY()) {
                    excludeWalkCluster(wedged);
                }
                targetBlock = null;
                setState(MinerState.WALKING);
                tickWalking();
                return;
            }

            // Layer ascent: may hop one layer UP onto an adjacent ledge instead of
            // working on where it stands. Rate-limited inside (a ledge has to exist
            // and offer new reach, then a dice roll, then a cooldown), so this costs
            // one cheap early-out on the ticks it does not fire. Placed before the
            // straggler check so a thinning layer resolves as "climb" before it can
            // resolve as "trek somewhere else".
            if (maybeArmAscent()) return;

            // Speed-first straggler abandonment: tickMining otherwise only leaves
            // MINING on an EMPTY sweep, so a wall that thins to a few reachable
            // stragglers keeps getting ground out slowly. Re-run the mine-vs-walk
            // decision each tick; once it says "walk to a denser mass" for a short
            // sustained window (so eating THROUGH a wall does not flap), drop the
            // leftovers and move on. mineBeatsWalk (relaxed for Sweep above) then
            // keeps us walking rather than snapping back onto the same blocks.
            if (!mineBeatsWalk(findBestReachableBlock(), findWalkTarget())) {
                if (++thinMassTicks >= STRAGGLER_ABANDON_TICKS) {
                    thinMassTicks = 0;
                    releaseCreepForward();
                    targetBlock = null;
                    setState(MinerState.WALKING);
                    tickWalking();
                    return;
                }
            } else {
                thinMassTicks = 0;
            }
            tickSweepMining(candidates, breakPaused);
            return;
        }

        float minP = minPitch.get().floatValue();
        float maxP = maxPitch.get().floatValue();

        if (rotate.get()) {
            // Select against the committed mining heading, not the live head: a
            // brief WALKING turn can have dragged the head toward a walk target
            // behind the mining face, and selecting from there picks a block
            // behind the player (the "digs a block behind, then turns back"
            // oscillation). Keep the committed heading until the player has
            // genuinely repositioned, then adopt the live head. The live head
            // (serverYaw/serverPitch) still drives on-target/dwell and the ease.
            boolean useCommittedRef = aimRefValid && !AimReferencePolicy.repositioned(
                aimRefX, aimRefZ, mc.player.getX(), mc.player.getZ(), AIM_REF_REPOSITION_DISTSQ);
            float selYaw = useCommittedRef ? aimRefYaw : serverYaw;
            float selPitch = useCommittedRef ? aimRefPitch : serverPitch;
            SweepAimController.TargetDecision d =
                sweep.tick(selYaw, selPitch, serverYaw, serverPitch, candidates, !breakPaused);

            // Endpoint pitch clamp follows the target's needed pitch when it
            // legitimately exceeds max-pitch (own-column straight-down digs,
            // which the reachability filter exempts) so the crosshair can land.
            float clampMax = maxP;
            if (d.targetId() != SweepAimController.NO_TARGET && d.pitch() > clampMax) {
                clampMax = Math.min(90f, d.pitch());
            }
            clampMaxPitch = clampMax;
            rotTargetYaw = d.yaw();
            rotTargetPitch = MathHelper.clamp(d.pitch(), minP, clampMax);

            // Block->block switch: schedule a fresh MightyMiner-style eased
            // transition to the new block (timed ease + scattered aim point +
            // optional settle hop). Not on the resting-target drift re-glide
            // (same id) — the ease is already holding on that block.
            long sweepTid = d.targetId();
            if (sweepTid != SweepAimController.NO_TARGET && sweepTid != prevSweepTargetId) {
                if (diagnostics.get()) diagWinTransitions++;
                scheduleTransition(BlockPos.fromLong(sweepTid));
            }
            prevSweepTargetId = sweepTid;

            // Commit to this target's heading as the selection reference for the
            // following ticks. It stays frozen while WALKING (tickMining is not
            // called there), anchored at the mining spot, so a walk turn cannot
            // yank the next selection behind — until AimReferencePolicy sees a
            // real reposition and the branch above falls back to the live head.
            if (sweepTid != SweepAimController.NO_TARGET) {
                aimRefYaw = rotTargetYaw;
                aimRefPitch = rotTargetPitch;
                aimRefX = mc.player.getX();
                aimRefZ = mc.player.getZ();
                aimRefValid = true;
            }

            driveRotation = true;
            // Gate the break on the block actually under the crosshair, not on the
            // sweep's angular distance to the deterministic aim-point centre. The
            // head eases to a randomized face-scatter point (scheduleTransition),
            // which can sit farther than the sweep dead-zone from that centre, so
            // d.onTarget() can read false while the crosshair visibly rests on the
            // target block — stalling the break. getCrosshairBlock() is the ground
            // truth for which block the next click hits.
            BlockPos crosshairBlock = getCrosshairBlock();
            crosshairOnTarget = crosshairBlock != null
                && sweepTid != SweepAimController.NO_TARGET
                && crosshairBlock.asLong() == sweepTid;

            // Diag: a MINING tick with a committed target whose crosshair has not
            // yet arrived is the break gate waiting out an eased head-turn — the
            // per-block re-aim cost that flat mining pays and dig-down does not.
            if (diagnostics.get() && !crosshairOnTarget
                    && sweepTid != SweepAimController.NO_TARGET) {
                diagWinStallTicks++;
            }

            // Stall rescue: the head is driven by the SCATTERED ease
            // (scheduleTransition), which fires only on a target CHANGE. For a
            // stable target the ease comes to rest on a scatter/edge point whose
            // float-degree-quantized angle makes getCrosshairBlock() graze into
            // air — so the crosshair never lands, the break gate never opens, and
            // with no re-aim the head holds LMB on air indefinitely (the observed
            // mine=40/brk=0/xAir=40 dead stalls). When the ease has SETTLED but
            // the crosshair is not on the target, re-aim straight (no scatter, no
            // bow) at the sweep's own validated aim — rotTargetYaw/Pitch is the
            // yaw/pitch of visibleAimPoint, the reliable central strike point the
            // candidate was accepted on — so the crosshair lands and mining
            // resumes. Only fires when settled+off-target, so the humanized
            // block-to-block ease is untouched.
            if (!crosshairOnTarget && sweepTid != SweepAimController.NO_TARGET
                    && miningRot != null && !miningRot.active()) {
                miningRot.clear();
                miningRot.queue(EaseRotation.buildHop(serverYaw, serverPitch,
                    rotTargetYaw, rotTargetPitch,
                    Math.max(1L, transitionTime.get() / 3L), maxTurnSpeed.get(), 0f));
                miningRot.start(serverYaw, serverPitch, nowMs());
            }
        } else {
            // No mining rotation: track the vanilla crosshair, still keep a
            // target for the attack-key logic and render.
            serverYaw = mc.player.getYaw();
            serverPitch = mc.player.getPitch();
            rot.sync(serverYaw, serverPitch);
            if (miningRot != null) miningRot.clear();
            driveRotation = false;
            crosshairOnTarget = true; // manual aim: never gate the break
            sweep.tick(serverYaw, serverPitch, candidates, !breakPaused);
        }

        targetBlock = sweep.targetId() == SweepAimController.NO_TARGET
            ? null : BlockPos.fromLong(sweep.targetId());
        if (renderNextTarget.get()) findNextTarget(); else nextTarget = null;

        if (tapCooldown > 0) tapCooldown--;

        if (breakPaused) {
            // Walking: keep aiming (above) but hold LMB up — do not break, and
            // do not force sneak (it would fight the walk).
            mineBlockHold(false);
        } else {
            switch (mineMode.get()) {
                case Hold ->
                    // Hold means hold: LMB stays down for the entire MINING state.
                    // Releasing it even for one tick — a crosshair raycast flicker, a
                    // retarget gap — reads as a separate click and resets vanilla
                    // break progress, so blocks never finish and get cycled through.
                    mineBlockHold(true);
                case Click -> {
                    BlockPos crosshair = getCrosshairBlock();
                    if (crosshair != null && blocksToMineSet.contains(crosshair)) {
                        tapOnce(crosshair);
                    }
                }
                case Adaptive -> tickAdaptiveBreak();
                case Sweep -> { /* handled by tickSweepMining */ }
            }

            if (useSneak.get() && mc.options != null) {
                mc.options.sneakKey.setPressed(true);
            }
        }
    }

    /**
     * Sweep mode: replicate manual "hold LMB and glide the crosshair across the
     * mass" mining. Every tick the head is aimed at the nearest-by-angle wanted
     * block <em>other</em> than the one currently under the crosshair, and
     * {@link #applyRotationFrame} moves it there at a constant {@code sweep-speed}
     * with no ease-out braking — so the head never stops on a block and never
     * waits for a break to register before moving on. The attack key stays held
     * (whitelist-gated in {@link #mineBlockHold}), breaking whatever the crosshair
     * crosses. This trades the per-block dwell + rest-to-rest deceleration of the
     * other modes (which cap dense mining at ~8-10 BPS) for continuous motion that
     * approaches the manual ceiling.
     */
    private void tickSweepMining(List<SweepAimController.Candidate> candidates, boolean breakPaused) {
        // Aim at a FAR block and glide the crosshair THROUGH the nearer ones,
        // breaking each as it crosses — a continuous sweep line, not a hop to a
        // single block. Targeting the nearest instead ping-pongs the head between
        // two neighbours (each arrival makes that block the one to avoid), so in
        // sparse terrain it hovers on the air between them and breaks nothing.
        //
        // Hold the current sweep endpoint until the crosshair essentially reaches
        // it, then pick a fresh far endpoint: recomputing "farthest" every tick
        // would jitter as blocks break. This yields long, stable passes across the
        // mass (lawnmowering back and forth as endpoints flip sides).
        // Freeze a forward reference heading (the candidate-centroid yaw) once per
        // MINING episode — NOT the live head, which moves with the sweep. "Farthest
        // from the live head" over a mass that RINGS the player (after the creep
        // buries the body inside it) is always the block ~180° behind; re-picking
        // chains those into full 360° spins. Anchoring to a frozen forward heading
        // bounds every dense pick to a forward cone, so the head can never be sent
        // behind. Front-drill (below) shares this reference, so it is seeded up
        // front. Re-seeds on a real WALKING->MINING reposition (sweepFaceValid
        // cleared in enterState).
        if (!sweepFaceValid) {
            double sx = 0, sz = 0;
            for (SweepAimController.Candidate c : candidates) {
                double r = Math.toRadians(c.yaw());
                sx += -Math.sin(r);
                sz += Math.cos(r);
            }
            sweepFaceYaw = (sx == 0 && sz == 0) ? serverYaw
                : (float) Math.toDegrees(Math.atan2(-sx, sz));
            sweepFaceValid = true;
        }
        int feetY = mc.player.getBlockPos().getY();

        SweepAimController.Candidate aim = null;

        // FRONT-DRILL (highest priority). The wide farthest-by-angle lawnmower below
        // glides straight (yaw,pitch) lines between wide-yaw / moderate-pitch
        // endpoints; a block DEAD AHEAD and LOW has a steep aim pitch (close + below
        // the eye) and sits BELOW the hull those lines span, so the sweep never
        // crosses it — "mined the far blocks, left the one right in front". Before
        // sweeping past it, drive the head straight down-forward onto that block.
        // Confined to a tight yaw window around the FROZEN forward heading (dead
        // ahead, not beside — a near-but-beside block would otherwise win farthest-
        // by-angle and pull the head sideways), body level only (no below-feet dig,
        // no fall risk), strictly below the current aim (a block the head is reaching
        // OVER), and only in the immediate front (near band). Picks the NEAREST by
        // eye distance and LATCHES it (frontDrillId) until it breaks: nearest commits
        // to ONE block (eye distance to a fixed block does not invert on arrival), so
        // it cannot ping-pong the way farthest-by-angle would. Does NOT touch
        // sweepEndpointId — the parked far sweep resumes seamlessly once the front
        // block is gone. This is a brief forward dip, NOT a pool restriction: the
        // lawnmower keeps its full candidate pool, so flat-wall ~20 BPS is unchanged.
        // Self-limiting — once the head is on the lowest front block nothing is left
        // strictly below it, so the sweep resumes (the human "sweep across, glance
        // down to clear the block at your feet, sweep across" cadence).
        if (frontFirst.get()) {
            double nearBandSq = nearMassGate() * nearMassGate();
            // Hold the latched block until it actually breaks. The "strictly below
            // current aim" test is only an ENTRY condition; it is dropped for the
            // hold, since once the head has dipped onto the block it is no longer
            // below the aim — keeping it would release the block mid-break and let
            // the head oscillate back to the far sweep.
            if (frontDrillId != Long.MIN_VALUE) {
                SweepAimController.Candidate held = null;
                for (SweepAimController.Candidate c : candidates) {
                    if (c.id() == frontDrillId) { held = c; break; }
                }
                if (held != null && FrontDrillPolicy.holds(
                        SweepAimController.wrapDegrees(held.yaw() - sweepFaceYaw),
                        BlockPos.fromLong(held.id()).getY(), feetY,
                        distSqOf(held), nearBandSq, FRONT_DRILL_YAW_DEG)) {
                    aim = held;
                } else {
                    frontDrillId = Long.MIN_VALUE; // broke / left the front → release the latch
                }
            }
            if (aim == null) {
                double bestD = Double.MAX_VALUE;
                for (SweepAimController.Candidate c : candidates) {
                    double d = distSqOf(c);
                    if (!FrontDrillPolicy.isEntry(
                            SweepAimController.wrapDegrees(c.yaw() - sweepFaceYaw),
                            BlockPos.fromLong(c.id()).getY(), feetY,
                            c.pitch(), serverPitch, d, nearBandSq,
                            FRONT_DRILL_YAW_DEG, FRONT_DRILL_MIN_DROP_DEG)) continue;
                    if (d < bestD) { bestD = d; aim = c; } // nearest by eye distance
                }
                if (aim != null) frontDrillId = aim.id();
            }
            if (aim != null && diagnostics.get()) diagWinFrontDrillTicks++;
        } else {
            frontDrillId = Long.MIN_VALUE;
        }

        // Priority focus: a latched priority block keeps the aim until it breaks —
        // a slow one would otherwise be crossed by the glide and left standing.
        // Called unconditionally so the cooldown advances even on a front-drill tick.
        SweepAimController.Candidate priorityHeld = priorityFocus.hold(candidates, aim != null);
        if (aim == null) aim = priorityHeld;

        // Held far endpoint: keep gliding to the current pass endpoint (a far block)
        // until the crosshair essentially reaches it, so the pass is one long stable
        // sweep and does not jitter as blocks break. Skipped when front-drill has
        // already claimed the aim this tick.
        if (aim == null && sweepEndpointId != Long.MIN_VALUE) {
            for (SweepAimController.Candidate c : candidates) {
                if (c.id() == sweepEndpointId) { aim = c; break; }
            }
            // Reached (within a block) or the endpoint block is gone → repick.
            if (aim != null && SweepAimController.angularDistance(
                    serverYaw, serverPitch, aim.yaw(), aim.pitch()) <= SWEEP_ENDPOINT_REACHED_DEG) {
                aim = null;
            }
        }
        // Fresh endpoint pick. Selection depends on how much mass is in reach:
        //  • Dense face (>= LOCAL_MASS_MIN candidates): aim at the FARTHEST block
        //    and glide the crosshair THROUGH the nearer ones — the fast lawnmower
        //    sweep that hits ~20 BPS on a wall.
        //  • Thin / scattered (only a few stragglers left): aim at the NEAREST
        //    block instead. Farthest-by-angle flips between opposite-side
        //    stragglers each time one is reached, swinging the head; since the
        //    creep walks in the body-facing direction, that swing makes the bot
        //    weave AROUND the last blocks ("circles a few blocks to break them").
        //    Nearest minimises head travel, so the bot picks the leftovers off in
        //    place and then the empty-candidate path (below) walks it on to the
        //    next mass. Leaving a couple blocks behind is fine — cleaning out the
        //    shaft is explicitly not the goal.
        if (aim == null) {
            // After a stall re-seed, force the NEAREST pick (skip the dense farthest
            // branch) so the head snaps to the closest block and breaks it at once,
            // instead of gliding to a far endpoint back across the gap that stalled us.
            if (!sweepReaimNearest && candidates.size() >= LOCAL_MASS_MIN) {
                // Dense wall: aim at the FARTHEST block WITHIN the forward cone and
                // glide the crosshair through the nearer ones (the ~20 BPS
                // lawnmower). The cone (|yaw - sweepFaceYaw| <= arc) drops only
                // blocks beside/behind the frozen face — exactly the spin-inducing
                // ones — never part of a clean frontal sweep across the face.
                //
                // Passage-first: while any BODY-LEVEL block (feet Y or feet+1, the
                // walkable 1x2 slot) remains in the cone, sweep ONLY those first so
                // a corridor opens across the face before the blocks above head are
                // touched (the human "make a passage, then clear the rest" order).
                // Once the body level is clear, the same wide sweep takes the blocks
                // above. This reorders vertically WITHOUT narrowing the yaw cone (no
                // BPS loss) and never touches below-feet blocks (no fall risk).
                float bestAng = -1f;
                if (passageFirst.get()) {
                    // Tier first, then the existing farthest-by-angle rule WITHIN that
                    // tier. With priority off the tier is 0 and every candidate carries
                    // 0, so this is identical to the previous behaviour.
                    int tier = sweepTier(candidates, c -> inSweepCone(c) && isBodyLevel(c, feetY));
                    for (SweepAimController.Candidate c : candidates) {
                        if (!inSweepCone(c)) continue;
                        if (!isBodyLevel(c, feetY)) continue; // body level only
                        if (c.priority() != tier) continue;
                        float ang = SweepAimController.angularDistance(serverYaw, serverPitch, c.yaw(), c.pitch());
                        if (ang > bestAng) { bestAng = ang; aim = c; }
                    }
                }
                if (aim == null) { // passage off, or body level already clear → full cone
                    int tier = sweepTier(candidates, this::inSweepCone);
                    for (SweepAimController.Candidate c : candidates) {
                        if (!inSweepCone(c)) continue;
                        if (c.priority() != tier) continue;
                        float ang = SweepAimController.angularDistance(serverYaw, serverPitch, c.yaw(), c.pitch());
                        if (ang > bestAng) { bestAng = ang; aim = c; }
                    }
                }
            }
            if (aim == null) {
                // Thin face OR the forward cone is empty (front cleared, only
                // side/rear blocks left): turn by the SMALLEST angle to the nearest
                // block — a single controlled turn, never a swing or a spin. This
                // is the anti-orbit thin behaviour; the straggler-abandonment gate
                // (tickMining, before here) walks us off a genuinely cleared face.
                // Unlike the two cone loops above, this branch sees candidates in EVERY
                // direction, and the tier is a hard filter rather than a bias — so an
                // unbounded tier would let a priority block behind the player become the
                // only admitted candidate and swing the head onto it, which is exactly
                // the spin this branch exists to avoid. Bound the tier by the same 90
                // degrees BlockPriorityPolicy caps its bias at, and skip the gate
                // entirely on a stall re-seed, whose whole job is to snap to the nearest
                // block and break it at once.
                boolean tierGate = !sweepReaimNearest && priorityActive();
                int tier = tierGate ? sweepTier(candidates,
                    c -> SweepAimController.angularDistance(serverYaw, serverPitch, c.yaw(), c.pitch())
                        <= BlockPriorityPolicy.MAX_DEG) : 0;
                float bestAng = Float.MAX_VALUE;
                for (SweepAimController.Candidate c : candidates) {
                    if (tierGate && c.priority() != tier) continue;
                    float ang = SweepAimController.angularDistance(serverYaw, serverPitch, c.yaw(), c.pitch());
                    if (ang < bestAng) { bestAng = ang; aim = c; }
                }
                if (aim == null && tierGate) {
                    // Nothing at that tier — e.g. the only block left is a priority block
                    // outside the turn budget. Never do worse than before the feature:
                    // fall back to the nearest of everything.
                    bestAng = Float.MAX_VALUE;
                    for (SweepAimController.Candidate c : candidates) {
                        float ang = SweepAimController.angularDistance(serverYaw, serverPitch, c.yaw(), c.pitch());
                        if (ang < bestAng) { bestAng = ang; aim = c; }
                    }
                }
            }
            sweepEndpointId = aim != null ? aim.id() : Long.MIN_VALUE;
            sweepReaimNearest = false; // one-shot consumed
            // Hold the aim on it if it is a priority block: the tier pick alone would
            // let the glide cross a slow one and leave it standing.
            priorityFocus.latch(aim);
        }
        if (aim == null) {                 // nothing to aim at this tick
            driveRotation = false;
            mineBlockHold(false);
            releaseCreepForward();
            return;
        }

        float minP = minPitch.get().floatValue();
        float maxP = maxPitch.get().floatValue();
        // Follow a steep own-column pitch when the target legitimately needs it.
        clampMaxPitch = aim.pitch() > maxP ? Math.min(90f, aim.pitch()) : maxP;
        rotTargetYaw = aim.yaw();
        rotTargetPitch = MathHelper.clamp(aim.pitch(), minP, clampMaxPitch);
        targetBlock = BlockPos.fromLong(aim.id());
        crosshairOnTarget = true;          // Sweep never gates the break on one target
        driveRotation = true;
        if (miningRot != null) miningRot.clear(); // the sweep drives the head itself

        if (renderNextTarget.get()) findNextTarget(); else nextTarget = null;

        // Continuous hold — the key difference from Hold mode and the reason
        // manual mining hits ~20 BPS: the attack key is NEVER released between
        // blocks. Releasing on every gap (as mineBlockHold does) resets vanilla
        // break progress and makes the re-press a fresh click with its own
        // cooldown. Hold straight THROUGH air gaps (getCrosshairBlock == null);
        // only release on a real non-wanted SOLID block so a whitelist user still
        // never breaks the wrong block. This keeps vanilla mining seamlessly as
        // the crosshair sweeps across the mass.
        boolean releaseForWhitelist = false;
        BlockPos cross = getCrosshairBlock();
        if (cross != null && !blocksToMineSet.contains(cross)) releaseForWhitelist = true;
        // Drive the vanilla key DIRECTLY, not via setAttackKeyPressed: that helper
        // bumps vanilla's timesPressed on every released->pressed edge, which the
        // server reads as a discrete CLICK. The sweep is a continuous HOLD (mirror
        // of mineBlockHold's hold path at ~4042), so a momentary release — an
        // aim==null tick, a whitelist graze, a brief candidate gap while the sweep
        // is stalled/marginal — must resume as a seamless hold, never machine-gun
        // into per-tick clicks (a public-server anti-cheat tell). Vanilla continuous
        // block-breaking is driven by isPressed(), not timesPressed, so a purely
        // held key still mines at full speed.
        if (mc.options != null) {
            mc.options.attackKey.setPressed(!breakPaused && !releaseForWhitelist);
        }
        if (!breakPaused && useSneak.get() && mc.options != null) {
            mc.options.sneakKey.setPressed(true);
        }

        // The other half of manual mining: creep forward INTO the wall while
        // holding LMB so the mined face keeps feeding new blocks at ideal reach,
        // instead of exhausting the static reachable strip and handing off to a
        // WALKING reposition every ~0.5s (the MINING<->WALKING churn that caps
        // flat throughput at 5-8 BPS while dig-down — always fed — hits ~20).
        // Don't creep while the crosshair rests on a non-wanted block: pushing
        // forward there just mashes the body into an unbreakable surface (the
        // wedge the stall watchdog otherwise has to rescue).
        tickCreepIntoWall(breakPaused || releaseForWhitelist);
    }

    /**
     * Hold forward into the wall while sweeping so the freshly mined face keeps
     * feeding blocks — the missing half of manual mining (hold LMB <em>and</em>
     * walk forward). Collision pins the body at the face; the instant the front
     * block breaks the body slides in one block and the next block sits at ideal
     * reach, so mining never runs dry and never has to hand off to WALKING.
     * Pushes only when a solid, wanted block is directly ahead at body height
     * (so it never walks off a ledge or trundles around a dig-down pit), sprint
     * off (a controlled creep, not a charge), and stands down entirely while
     * {@code pause-mining-while-moving} is set — that setting forbids breaking
     * while walking, which the creep would violate.
     */
    private void tickCreepIntoWall(boolean breakPaused) {
        if (mc.options == null) return;
        boolean creep = creepIntoWall.get()
            && !breakPaused
            && !pauseMiningWhileMoving.get()
            && wallInFront();
        mc.options.forwardKey.setPressed(creep);
        if (creep) {
            mc.options.sprintKey.setPressed(false);
            if (diagnostics.get()) diagWinFwdTicks++;
        }
    }

    /** Release the creep keys — called on every MINING path that is not actively
     *  eating into a wall, so a forward press never leaks into IDLE or a stalled
     *  sweep. (WALKING re-drives forward itself via moveToward.) */
    private void releaseCreepForward() {
        if (mc.options == null) return;
        mc.options.forwardKey.setPressed(false);
        mc.options.sprintKey.setPressed(false);
    }

    /**
     * True when a solid, wanted (in {@link #blocksToMineSet}) block sits directly
     * ahead of the body within ~1.3 blocks at feet or eye height — i.e. we are
     * pressed against a wall face to eat into, as opposed to facing open air or
     * aiming down at the floor. Probing the mine set (not raw collision) ties the
     * creep to blocks we actually intend to break: on a dig-down the blocks ahead
     * at body height are air, so this returns false and the creep never trundles
     * around the pit rim.
     */
    private boolean wallInFront() {
        if (mc.player == null || blocksToMineSet.isEmpty()) return false;
        double yawRad = Math.toRadians(mc.player.getYaw());
        double fx = -Math.sin(yawRad);
        double fz = Math.cos(yawRad);
        double px = mc.player.getX();
        double pz = mc.player.getZ();
        double feetY = mc.player.getY();
        double eyeY = mc.player.getEyePos().y;
        // Probe the whole horizontal corridor out to mining range, not just the
        // 1-block skin: the bot mines from a stand-off (range ~4.5), so a wall it
        // is actively mining is typically 2-3 blocks ahead. Pressing forward then
        // both CLOSES that gap and keeps eating in — the human mines pressed right
        // against the face, we replicate by creeping up to it. A wanted block at
        // body height ahead means solid mass (not a hole), so forward is safe.
        double maxD = Math.min(range.get(), 4.0);
        for (double d = 0.5; d <= maxD; d += 0.5) {
            double ax = px + fx * d;
            double az = pz + fz * d;
            if (blocksToMineSet.contains(BlockPos.ofFloored(ax, feetY, az))) return true;
            if (blocksToMineSet.contains(BlockPos.ofFloored(ax, eyeY, az))) return true;
        }
        return false;
    }

    /** Squared eye-to-block-center distance of a sweep candidate — the "how far in
     *  front" metric front-drill ranks by (nearest first). */
    private double distSqOf(SweepAimController.Candidate c) {
        return mc.player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(BlockPos.fromLong(c.id())));
    }

    /** Flatten the block-priorities rows into {@link #priorityMap}. A block listed
     *  in several rows takes the HIGHEST level among them. */
    private void rebuildPriorityMap() {
        priorityMap.clear();
        for (BlockPriority row : blockPriorities.get()) {
            for (Block block : row.getBlocks()) {
                priorityMap.merge(block, row.getPriority(), Math::max);
            }
        }
    }

    /** Whether priority may influence target selection at all. When false both
     *  selectors stay on their original code paths — an unconfigured feature must
     *  cost nothing in a hot path this module has repeatedly had latency problems
     *  in. */
    private boolean priorityActive() {
        return !priorityMap.isEmpty() && priorityStrength.get() > 0;
    }

    /** Configured priority level of a block, 0 when it is in no row. */
    private int priorityOf(BlockState state) {
        return priorityMap.getOrDefault(state.getBlock(), 0);
    }

    /** Candidate lies inside the frozen forward sweep cone. */
    private boolean inSweepCone(SweepAimController.Candidate c) {
        return Math.abs(SweepAimController.wrapDegrees(c.yaw() - sweepFaceYaw)) <= SWEEP_FORWARD_ARC_DEG;
    }

    /** Candidate sits in the walkable 1x2 body slot (feet or feet+1). */
    private static boolean isBodyLevel(SweepAimController.Candidate c, int feetY) {
        int by = BlockPos.fromLong(c.id()).getY();
        return by == feetY || by == feetY + 1;
    }

    /** Tier the Sweep endpoint pick restricts itself to, or 0 when priority is off. */
    private int sweepTier(List<SweepAimController.Candidate> candidates,
                          Predicate<SweepAimController.Candidate> filter) {
        return priorityActive() ? SweepPriorityFocus.tier(candidates, filter) : 0;
    }

    private List<SweepAimController.Candidate> collectAimCandidates() {
        List<SweepAimController.Candidate> candidates = new ArrayList<>();
        if (mc.player == null || mc.world == null) return candidates;

        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        double rangeSq = range.get() * range.get();

        // Top-down: blocks below the feet are the floor the player stands
        // on. Mining them while a NEAR at-or-above mass is still walkable digs
        // a pit the player cannot climb out of, stranding the upper blocks
        // unmined — the floor unlocks when the remaining walkable work is
        // itself below (layer descent, cleanup) or the upper mass is too far
        // to be stranded from (flat field: dig down where you stand).
        BlockPos walkTarget = findWalkTarget();
        // Layer done → descend: the floor unlocks and the far upper crumbs of the
        // spent layer are dropped so the sweep commits to digging straight down
        // instead of trekking across the layer to a lone leftover.
        boolean descend = descendNow();
        boolean digDownAllowed = descend || floorMiningAllowed(walkTarget);
        double nearGateSq = nearMassGate() * nearMassGate();
        boolean priorityOn = priorityActive();
        int priorityPct = priorityStrength.get();

        for (BlockPos pos : blocksToMine) {
            if (isStuckSkipped(pos)) continue; // won't break — skip (unless it's all that's left)
            boolean below = pos.getY() < playerPos.getY();
            if (below && !digDownAllowed) continue;

            Vec3d blockCenter = Vec3d.ofCenter(pos);
            double distSq = eyePos.squaredDistanceTo(blockCenter);
            if (distSq > rangeSq) continue;
            // Descending: abandon the scattered upper crumbs beyond arm's reach
            // (the allowed <20% remnant). A crumb still snug at the feet is mined
            // in passing, but nothing far enough to require a trek.
            if (descend && !below && distSq > nearGateSq) continue;

            BlockEval e = evalAt(playerPos, pos);
            if (e.state.isAir()) continue;
            if (e.hardness < 0) continue;

            if (e.breakDelta <= 0f) continue; // current tool cannot make progress

            if (!e.accessible) continue;
            // The sweep aims at the exact point the visibility raycast passed,
            // so the crosshair is guaranteed to land on this block and not on
            // whatever is in front of it.
            Vec3d aimPoint = visibleAimPoint(pos);
            if (aimPoint == null) continue;

            int breakTicks = e.breakTicks;
            // MightyMiner-style selection cost (non-angular part; the sweep adds
            // the angular term with coefficient 1, and priority == 1). breakTicks
            // stands in for hardness/miningSpeed. Floor blocks still go last: mine
            // everything at eye level first, then take the ground out from under
            // yourself (our dig-down safety, absent from MightyMiner).
            float costBias = breakTicks * MINING_COEF + (float) distSq * DISTANCE_COEF;
            if (pos.getY() < playerPos.getY()) {
                costBias += (playerPos.getY() - pos.getY()) * 10f;
            }
            // Priority: lower the selection cost of wanted blocks so they go first
            // among everything already in reach. Bounded to BlockPriorityPolicy's
            // 90 degrees, so it can never justify turning to a block behind us.
            //
            // A large enough bonus CAN outweigh the below-feet term above, promoting
            // a priority floor block over the walkable face. That is safe by
            // construction: pit safety is the digDownAllowed gate a few lines up,
            // which skips floor blocks outright when mining them could strand an
            // upper mass. The below-feet term is only a top-down ORDERING preference
            // among floor blocks that gate has already cleared.
            int blockPriority = priorityOn ? priorityOf(e.state) : 0;
            if (priorityOn) {
                costBias += BlockPriorityPolicy.sweepBias(blockPriority, priorityPct);
            }

            candidates.add(new SweepAimController.Candidate(
                pos.asLong(), getYaw(aimPoint), getPitch(aimPoint), costBias, breakTicks,
                blockPriority));
        }
        return candidates;
    }

    /**
     * Whether collectAimCandidates would yield at least one block right now —
     * the same filters (range, hardness, tool progress, floor dig-down veto,
     * accessibility, visible aim point), early-outing on the first hit. Every
     * MINING entry is gated on this rather than on findBestReachableBlock() !=
     * null: findBestReachableBlock ignores the dig-down veto, so a floor block
     * it reports as "reachable" can be filtered out of the actual sweep, leaving
     * MINING with nothing to do. Gating here guarantees an unworkable walk
     * target instead falls through to the walk/exclusion path (forward progress)
     * rather than flapping MINING<->WALKING while mining nothing.
     */
    private boolean hasMineableCandidate() {
        if (mc.player == null || mc.world == null) return false;

        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        double rangeSq = range.get() * range.get();
        // Mirror collectAimCandidates' descend gating so MINING is only entered
        // on a block the sweep will actually keep (else it flaps MINING<->WALKING
        // on a far crumb collectAimCandidates drops).
        boolean descend = descendNow();
        boolean digDownAllowed = descend || floorMiningAllowed(findWalkTarget());
        double nearGateSq = nearMassGate() * nearMassGate();

        for (BlockPos pos : blocksToMine) {
            if (isStuckSkipped(pos)) continue;
            boolean below = pos.getY() < playerPos.getY();
            if (below && !digDownAllowed) continue;
            double distSq = eyePos.squaredDistanceTo(Vec3d.ofCenter(pos));
            if (distSq > rangeSq) continue;
            if (descend && !below && distSq > nearGateSq) continue;

            BlockState blockState = mc.world.getBlockState(pos);
            if (blockState.isAir() || blockState.getHardness(mc.world, pos) < 0) continue;
            if (blockState.calcBlockBreakingDelta(mc.player, mc.world, pos) <= 0f) continue;
            if (!isBlockAccessible(playerPos, pos)) continue;
            if (visibleAimPoint(pos) == null) continue;

            return true;
        }
        return false;
    }

    private static long nowMs() {
        return System.nanoTime() / 1_000_000L;
    }

    /** Sample the rotation driver by wall-clock time and apply it to the player.
     *  Runs every rendered frame so aiming is smooth regardless of the tick
     *  rate; the tick only decides the target and schedules the motion. */
    private void applyRotationFrame() {
        if (mc.player == null || !driveRotation) {
            // Not driving: drop the carried velocity and the command history so
            // resuming eases from a standstill instead of flinging the head with
            // a stale frame gap. Also give up ownership of the camera — anything
            // that happens to it from here is the player's, and the deactivate
            // restore must not claim it back.
            slew.reset();
            lastRotFrameMs = Long.MIN_VALUE;
            cameraOwned = false;
            return;
        }

        long now = nowMs();
        float yaw, pitch;

        if (state == MinerState.MINING && mineMode.get() == MineMode.Sweep) {
            // Sweep: glide toward the target at a constant sweep-speed with NO
            // ease-out braking, so the head never decelerates to a stop on a
            // block — it crosses the mass continuously. Not floored/capped by
            // max-turn-speed (that is the whole point of the mode).
            float dtSec = lastSweepFrameMs == Long.MIN_VALUE ? 0f
                : Math.max(0f, (now - lastSweepFrameMs) / 1000f);
            lastSweepFrameMs = now;
            float tPitch = MathHelper.clamp(rotTargetPitch, minPitch.get().floatValue(), clampMaxPitch);
            float step = (float) (sweepSpeed.get() * dtSec);
            SweepAimController.Aim g =
                SweepAimController.glide(serverYaw, serverPitch, rotTargetYaw, tPitch, step);
            yaw = g.yaw();
            pitch = g.pitch();
        } else if (state == MinerState.MINING) {
            // Mining uses the eased block-to-block transition. While a transition
            // is in flight, sample it; once it arrives (or before the first one
            // is scheduled) hold the last applied look so the head never snaps.
            if (miningRot != null && miningRot.active()) {
                EaseRotation.Aim a = miningRot.sample(now);
                yaw = a.yaw();
                pitch = MathHelper.clamp(a.pitch(), minPitch.get().floatValue(), clampMaxPitch);
            } else {
                yaw = serverYaw;
                pitch = serverPitch;
            }
        } else {
            // Walking/returning: the bounded-rate FOLLOW turn toward the path.
            if (rot == null) {
                slew.reset();
                lastRotFrameMs = Long.MIN_VALUE;
                cameraOwned = false;
                return;
            }
            RotationController.Aim a = rot.sample(now, rotTargetYaw, rotTargetPitch);
            yaw = a.yaw();
            pitch = a.pitch();
        }

        // Organic "oval" humanizer (Sweep only): overlay a small yaw+pitch
        // oscillation on the ACTUAL head so the crosshair traces a slowly drifting
        // horizontal oval, not a rigid line — the clean glide value (yaw/pitch) is
        // still what feeds serverYaw/serverPitch, so the endpoint/reached math and
        // targeting are untouched; only the rendered/broken crosshair wobbles.
        float appliedYaw = yaw;
        float appliedPitch = pitch;
        if (state == MinerState.MINING && mineMode.get() == MineMode.Sweep) {
            if (sweepWobble.get() > 0) {
                double t = now / 1000.0;
                float amp = sweepWobble.get().floatValue();
                appliedYaw += amp * (float) Math.sin(t * WOBBLE_YAW_W);
                appliedPitch += amp * 0.5f * (float) Math.cos(t * WOBBLE_PITCH_W);
            }
            // Aperiodic tremor on top of the (regular) wobble/glide so the head
            // path never repeats — the smooth curve is the bot tell.
            if (sweepJitter.get() > 0) {
                double jdt = lastJitterFrameMs == Long.MIN_VALUE ? 0.0 : (now - lastJitterFrameMs) / 1000.0;
                rotJitter.advance(jdt);
                lastJitterFrameMs = now;
                float jamp = sweepJitter.get().floatValue();
                appliedYaw += (float) rotJitter.yawOffset(jamp);
                appliedPitch += (float) rotJitter.pitchOffset(jamp * 0.5f);
            }
            appliedPitch = MathHelper.clamp(appliedPitch, minPitch.get().floatValue(), clampMaxPitch);
        }

        // Single choke point. Everything above produced a POSITION for this
        // frame; assigning it directly is what makes the head jerk, because a
        // driver hand-off or a REST tracker landing on its target moves that
        // position by degrees in one frame (a teleport), and a constant-speed
        // glide starts/stops/reverses with an instant change of velocity. The
        // slew TRACKS the command instead, so the head's velocity is continuous
        // whatever happened upstream. It also subsumes the old no-wrap fix: the
        // result is built as liveHead + step, so the raw yaw delta on the wire is
        // bounded by the speed ceiling (Grim's AimModulo360), and a rotation
        // applied underneath us is eased away rather than snapped back.
        float dtRot = lastRotFrameMs == Long.MIN_VALUE ? 0f
            : Math.max(0f, (now - lastRotFrameMs) / 1000f);
        lastRotFrameMs = now;
        RotationSlew.Aim out = slew.advance(mc.player.getYaw(), mc.player.getPitch(),
            appliedYaw, appliedPitch, dtRot, headSmoothing.get() / 1000f, headSpeedCeiling());
        appliedYaw = out.yaw();
        appliedPitch = AimSafety.sanitizePitch(out.pitch(), serverPitch);

        // The last guard before the wire. A non-finite angle survives a clamp —
        // MathHelper.clamp is min(max(v,lo),hi) and both propagate NaN — and would go
        // straight out in the movement packet, where Grim's BadPacketsD is waiting;
        // that check is live by default and its source comment reads "// Ban.".
        // Dropping one frame of aim costs a frame; emitting the packet costs the
        // account. Re-prime so the next frame anchors on the live head.
        if (!AimSafety.isWritable(appliedYaw, appliedPitch)) {
            slew.reset();
            lastRotFrameMs = Long.MIN_VALUE;
            cameraOwned = false;
            return;
        }

        mc.player.setYaw(appliedYaw);
        mc.player.setPitch(appliedPitch);
        cameraOwned = true;
        // serverYaw/serverPitch stay the CLEAN driver position (no wobble, no
        // slew lag), so the endpoint/reached math and target selection are
        // unchanged — same contract the wobble has always had.
        serverYaw = yaw;
        serverPitch = pitch;
        // Record the applied mining look so restoreRotation on deactivate snaps
        // back to where the crosshair actually ended.
        lastMiningYaw = appliedYaw;
        lastMiningPitch = appliedPitch;
    }

    /** Angular speed ceiling for the head smoother: the fastest any driver is
     *  ever MEANT to turn, plus headroom so correcting a lag never throttles a
     *  legitimate turn. This is also the speed a teleporting command is served
     *  at, so the head never moves faster than the module's own fastest sweep. */
    private float headSpeedCeiling() {
        float walkCruise = RotationController.cappedCruise(
            rotationSpeed.get().floatValue() * 20f * WALK_TURN_MULTIPLIER, maxTurnSpeed.get());
        float fastest = Math.max(walkCruise, sweepSpeed.get().floatValue());
        // Floor covers the drivers that deliberately ignore max-turn-speed (the
        // small-turn snap hop), so smoothing never stretches one of those out.
        return Math.max(fastest, SLEW_MIN_CEILING) * SLEW_SPEED_HEADROOM;
    }

    // =========================================================================
    // State: WALKING
    // =========================================================================

    private void tickWalking() {
        if (mc.player == null || mc.world == null) return;

        // A committed layer hop owns the movement until it lands or expires; when
        // it ends it falls through to the normal walk decision below.
        if (ascentTarget != null && tickAscentHop()) return;

        BlockPos walkTarget = findWalkTarget();
        if (walkTarget == null) {
            // Walk targets exhausted - mine whatever is still workable here.
            if (hasMineableCandidate()) {
                setState(MinerState.MINING);
                tickMining();
            } else {
                setState(MinerState.IDLE);
            }
            return;
        }

        // Set nextTarget for render
        nextTarget = walkTarget;

        // Mine instead of walking under the same rule as IDLE — an asymmetric
        // guard here re-strands the player, because tickMining exits to WALKING
        // on an empty sweep and this is where it lands. See mineBeatsWalk.
        if (mineBeatsWalk(findBestReachableBlock(), walkTarget) && hasMineableCandidate()) {
            setState(MinerState.MINING);
            tickMining();
            return;
        }

        // Decide: pathfinder or simple movement
        if (usePathfinder.get() && autoWalk.get()) {
            if (checkNoProgress(walkTarget)) {
                // Not getting any closer for 3s - give up this cluster and mine
                // whatever is reachable instead of re-picking another far one.
                giveUpWalk(walkTarget);
                return;
            }
            handlePathfinding(walkTarget);
        } else {
            // Walk to a spot the block is minable from, not to the block
            // itself: walking under a ceiling block wedges the player below it.
            BlockPos standSpot = miningSpotFor(walkTarget);
            if (standSpot == null) {
                excludeWalkColumn(walkTarget);
                releaseAllKeys();
                // No spot to work this column from: mine workable blocks here
                // rather than idling against an unworkable target.
                if (hasMineableCandidate()) {
                    setState(MinerState.MINING);
                    tickMining();
                }
                return;
            }
            // Standing on the mining spot is as close as it gets - sweep from
            // here even if the mass gate distance is not met (ceiling blocks).
            double spotDx = standSpot.getX() + 0.5 - mc.player.getX();
            double spotDz = standSpot.getZ() + 0.5 - mc.player.getZ();
            if (spotDx * spotDx + spotDz * spotDz <= 1.0 && hasMineableCandidate()) {
                releaseAllKeys();
                setState(MinerState.MINING);
                tickMining();
                return;
            }
            if (checkNoProgress(standSpot)) {
                giveUpWalk(walkTarget);
                return;
            }
            // moveToward() pre-rotates toward the stand spot via the frame driver
            // and gates forward on facing, so it never crabs sideways.
            moveToward(standSpot);
        }
    }

    /**
     * Progress-based stuck detection: strafe/back-off oscillation and jumping
     * in place keep the player moving without ever getting closer, so
     * tick-to-tick displacement cannot detect them. Stuck = the horizontal
     * distance to the destination has not improved for WALKING_STUCK_THRESHOLD
     * ticks.
     */
    private boolean checkNoProgress(BlockPos dest) {
        if (!dest.equals(progressDest)) {
            progressDest = dest;
            bestProgressDist = Double.MAX_VALUE;
            walkingStuckTicks = 0;
        }
        double dx = dest.getX() + 0.5 - mc.player.getX();
        double dz = dest.getZ() + 0.5 - mc.player.getZ();
        double dist = Math.sqrt(dx * dx + dz * dz);
        if (dist < bestProgressDist - 0.05) {
            bestProgressDist = dist;
            walkingStuckTicks = 0;
            return false;
        }
        if (++walkingStuckTicks < WALKING_STUCK_THRESHOLD) return false;
        walkingStuckTicks = 0;
        return true;
    }

    // =========================================================================
    // State: RETURNING
    // =========================================================================

    private void tickReturning() {
        if (mc.player == null || mc.world == null) return;

        BlockPos playerPos = mc.player.getBlockPos();

        // Check if back inside area
        if (isInsideMiningArea(playerPos)) {
            setState(MinerState.IDLE);
            return;
        }

        // Check if we can mine from here (even though outside area)
        if (hasMineableCandidate()) {
            setState(MinerState.MINING);
            tickMining();
            return;
        }

        // Find return target if needed
        if (returnTarget == null) {
            returnTarget = findReturnTarget(playerPos);
            if (returnTarget == null) {
                // Can't find return target - try area center
                returnTarget = getAreaCenter();
            }
        }

        if (returnTarget == null) {
            setState(MinerState.IDLE);
            return;
        }

        // Stuck detection for returning too (progress-based, see tickWalking)
        if (checkNoProgress(returnTarget)) {
            // Give up returning, try mining from here
            setState(MinerState.IDLE);
            return;
        }

        // Move toward return target
        if (usePathfinder.get() && autoWalk.get()) {
            handlePathfinding(returnTarget);
        } else {
            // moveToward() pre-rotates via the frame driver and gates forward on facing.
            moveToward(returnTarget);
        }
    }

    // =========================================================================
    // Should Return Check
    // =========================================================================

    private boolean shouldReturn() {
        if (!useArea.get() || !returnToArea.get()) return false;
        if (mc.player == null) return false;

        BlockPos playerPos = mc.player.getBlockPos();
        if (isInsideMiningArea(playerPos)) return false;

        // If we can still mine blocks from outside the area, don't return
        if (findBestReachableBlock(false) != null) return false;

        // Check if we're within return distance
        double distToArea = getDistanceToArea(playerPos);
        return distToArea <= maxReturnDistance.get();
    }

    // =========================================================================
    // Block Scanning
    // =========================================================================

    private void scanBlocks() {
        blocksToMine.clear();
        blocksToMineSet.clear();
        // Before the world guard: the map depends only on settings, so it must end
        // up correct even on a scan that bails out with no player/world.
        rebuildPriorityMap();
        if (mc.player == null || mc.world == null) return;

        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();

        double extendedRange = range.get() * 3;
        double extendedRangeSq = extendedRange * extendedRange;

        int minX, minY, minZ, maxX, maxY, maxZ;

        if (useArea.get()) {
            minX = Math.min(pos1.get().getX(), pos2.get().getX());
            minY = Math.min(pos1.get().getY(), pos2.get().getY());
            minZ = Math.min(pos1.get().getZ(), pos2.get().getZ());
            maxX = Math.max(pos1.get().getX(), pos2.get().getX());
            maxY = Math.max(pos1.get().getY(), pos2.get().getY());
            maxZ = Math.max(pos1.get().getZ(), pos2.get().getZ());
        } else {
            int radius = (int) Math.ceil(extendedRange);
            minX = playerPos.getX() - radius;
            minY = playerPos.getY() - radius;
            minZ = playerPos.getZ() - radius;
            maxX = playerPos.getX() + radius;
            maxY = playerPos.getY() + radius;
            maxZ = playerPos.getZ() + radius;
        }

        // Layer bounds
        int layerMinY = minY;
        int layerMaxY = maxY;
        if (useArea.get() && layerMining.get()) {
            int[] bounds = getCurrentLayerBounds();
            if (bounds != null) {
                layerMinY = bounds[0];
                layerMaxY = bounds[1];
            }
        }

        // Hoisted out of the ~24k-cell loop (settings don't change mid-scan);
        // the area-mode distance branch was dead (`useArea && !useArea`), so the
        // per-cell distance is only needed — and only computed — in radius mode.
        boolean area = useArea.get();
        ListMode mode = listMode.get();
        var wl = whitelist.get();
        var bl = blacklist.get();
        final double eyeX = eyePos.x, eyeY = eyePos.y, eyeZ = eyePos.z;
        BlockPos.Mutable probe = new BlockPos.Mutable();

        for (int x = minX; x <= maxX; x++) {
            for (int y = layerMinY; y <= layerMaxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if (!area) {
                        double cx = x + 0.5 - eyeX, cy = y + 0.5 - eyeY, cz = z + 0.5 - eyeZ;
                        if (cx * cx + cy * cy + cz * cz > extendedRangeSq) continue;
                    }

                    probe.set(x, y, z);
                    BlockState blockState = mc.world.getBlockState(probe);
                    if (blockState.isAir()) continue;
                    if (blockState.getHardness(mc.world, probe) < 0) continue;

                    Block block = blockState.getBlock();
                    if (mode == ListMode.Whitelist && !wl.contains(block)) continue;
                    if (mode == ListMode.Blacklist && bl.contains(block)) continue;

                    blocksToMine.add(probe.toImmutable());
                }
            }
        }

        // Sort by distance, penalize blocks above player when jump is disabled.
        // Key is computed inline (no Vec3d.ofCenter allocation per comparison).
        // eyeX/eyeY/eyeZ hoisted above the scan loop are reused here.
        final boolean penalizeUp = !allowJump.get();
        final int refY = playerPos.getY();
        blocksToMine.sort(Comparator.comparingDouble(pos -> {
            double dx = pos.getX() + 0.5 - eyeX;
            double dy = pos.getY() + 0.5 - eyeY;
            double dz = pos.getZ() + 0.5 - eyeZ;
            double baseDist = dx * dx + dy * dy + dz * dz;
            if (penalizeUp && pos.getY() > refY) {
                baseDist += 1000.0 * (pos.getY() - refY);
            }
            return baseDist;
        }));

        blocksToMineSet.addAll(blocksToMine);

        // Staleness backstop: a periodic rescan (>= every SCAN_INTERVAL, or
        // EMPTY_SCAN_INTERVAL ticks while idle) refreshes the cross-tick
        // aim/eval caches so any world change not caught by the onTick
        // eye-move/tool-change/break-watch triggers is bounded to this window.
        evalMemo.clear();
        aimPointMemo.clear();
    }

    // =========================================================================
    // Target Selection
    // =========================================================================

    private BlockPos findBestReachableBlock() {
        return findBestReachableBlock(true);
    }

    /**
     * @param gateAirborne when true, mid-air only insta-breakable blocks count
     *   as reachable (stops jump-and-swing loops on the MINING entry paths).
     *   shouldReturn passes false: an already-active MINING state must survive
     *   airborne blips, or every hop would release LMB and reset progress.
     */
    private BlockPos findBestReachableBlock(boolean gateAirborne) {
        if (mc.player == null || mc.world == null || blocksToMine.isEmpty()) return null;

        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        double rangeSq = range.get() * range.get();
        // Water and ladders are not "mid-jump": the player holds position and
        // mines fine there (break delta is penalized ~5x afloat and would
        // wrongly fail the insta check forever).
        boolean airborne = gateAirborne && !mc.player.isOnGround()
            && !mc.player.isTouchingWater() && !mc.player.isClimbing();

        BlockPos best = null;
        double bestDistSq = Double.MAX_VALUE;
        // At-or-above-feet blocks outrank the floor regardless of distance:
        // the block underfoot is always the nearest one, and picking it first
        // is what dug the player into pits below the remaining mass.
        boolean bestIsUpper = false;
        // Layer done → descend: the unconditional upper preference is exactly
        // what hides the floor while a far crumb lingers, so ignore far upper
        // crumbs here too. With them gone this returns the floor, and the
        // mine-vs-walk gate then digs down instead of trekking to a leftover.
        boolean descend = descendNow();
        double nearGateSq = descend ? nearMassGate() * nearMassGate() : 0.0;

        for (BlockPos pos : blocksToMine) {
            if (isStuckSkipped(pos)) continue;
            boolean upper = pos.getY() >= playerPos.getY();
            if (bestIsUpper && !upper) continue;

            Vec3d blockCenter = Vec3d.ofCenter(pos);
            double distSq = eyePos.squaredDistanceTo(blockCenter);
            if (distSq > rangeSq) continue;
            if (descend && upper && distSq > nearGateSq) continue;
            if (upper == bestIsUpper && distSq >= bestDistSq) continue;

            BlockEval e = evalAt(playerPos, pos);
            if (e.state.isAir()) continue;
            if (e.hardness < 0) continue;

            // Mid-air a block is only worth targeting when it insta-breaks:
            // slower tools cannot finish before landing, which caused an
            // endless jump-and-swing loop against blocks visible only at the
            // jump apex.
            if (airborne && e.breakDelta < 1.0F) continue;

            if (!e.accessible) continue;
            if (!reachableFromEye(pos)) continue;

            best = pos;
            bestDistSq = distSq;
            bestIsUpper = upper;
        }

        return best;
    }

    /**
     * Where to walk when nothing is reachable: the <em>nearest</em> mass dense
     * enough to be worth approaching, not the densest one anywhere (which sent
     * the miner trekking past nearer blocks) and not a lone straggler (which
     * produces the half-block-shuffle-and-nibble pattern). Score is capped
     * density minus a distance-dominant penalty; lone stragglers are a fallback
     * only when no real mass remains. See {@link WalkTargetPolicy}. The winner is
     * cached briefly — the scan is O(n * 125) — and recomputed when it breaks,
     * gets excluded or goes stale.
     */
    private BlockPos findWalkTarget() {
        if (walkTargetTickValid) return walkTargetTick;
        walkTargetTick = computeWalkTarget();
        walkTargetTickValid = true;
        return walkTargetTick;
    }

    private BlockPos computeWalkTarget() {
        if (mc.player == null || blocksToMine.isEmpty()) return null;

        if (walkTargetCached != null
            && ++walkTargetCacheAge <= WALK_TARGET_CACHE_TICKS
            && blocksToMineSet.contains(walkTargetCached)
            && !walkExclusions.isExcluded(walkTargetCached.asLong())) {
            walkTargetViable = walkTargetCachedViable; // keep viability in sync on a cache hit
            return walkTargetCached;
        }
        walkTargetCacheAge = 0;
        walkTargetCached = null;

        BlockPos best = scanWalkTarget();

        // Safety valve: a session-long build-up of walk-target exclusions can
        // bury every workable mass so the scan finds nothing and the miner idles
        // until 30s TTLs expire — the "toggle it off/on to reposition again" bug
        // in the default (non-layer) config, where nothing else clears the set.
        // When starved, wipe the exclusions once (rate-limited) and re-scan: the
        // automatic equivalent of a manual toggle.
        if (WalkStarvationPolicy.shouldClearExclusions(
                best == null, walkExclusions.size(), walkExclusionClearCooldown)) {
            walkExclusions.clear();
            walkExclusionClearCooldown = WALK_EXCLUSION_CLEAR_COOLDOWN;
            best = scanWalkTarget();
        }

        walkTargetCached = best;
        walkTargetCachedViable = walkTargetViable;
        return best;
    }

    /**
     * Score every non-excluded, surface-exposed block by cluster density (minus
     * distance and top-down penalties) and return the best walk target, or null
     * if none qualifies. Extracted from {@link #computeWalkTarget()} so the
     * exclusion safety valve can re-run it after a clear. Caller guarantees
     * {@code mc.player != null} and a non-empty {@code blocksToMine}.
     */
    private BlockPos scanWalkTarget() {
        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        // Best among viable masses (cluster >= MIN_VIABLE_CLUSTER) and its
        // no-jump variant; plus a fallback over ANY candidate so lone stragglers
        // are still eventually mined when no real mass remains. See WalkTargetPolicy.
        BlockPos best = null;
        double bestScore = -Double.MAX_VALUE;
        BlockPos bestNoJump = null;
        double bestNoJumpScore = -Double.MAX_VALUE;
        BlockPos fallback = null;
        double fallbackScore = -Double.MAX_VALUE;
        BlockPos.Mutable probe = new BlockPos.Mutable();

        for (BlockPos pos : blocksToMine) {
            if (walkExclusions.isExcluded(pos.asLong())) continue;
            if (stuckBlocks.isExcluded(pos.asLong())) continue; // don't walk to a block that won't break
            // Buried interior blocks score highest on cluster density but have
            // no exposed face to stand at or aim for: walking to them cycles
            // through no-stand-spot exclusions. Approach the mass by its
            // surface — the face of a thick wall scores nearly as high.
            if (!hasAirNeighbor(pos)) continue;

            int cluster = 0;
            for (int dx = -2; dx <= 2; dx++) {
                for (int dy = -2; dy <= 2; dy++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        probe.set(pos.getX() + dx, pos.getY() + dy, pos.getZ() + dz);
                        if (blocksToMineSet.contains(probe)) cluster++;
                    }
                }
            }
            double dist = Math.sqrt(eyePos.squaredDistanceTo(Vec3d.ofCenter(pos)));
            // Nearest-among-viable, capped-density scoring (was cluster - dist*0.5,
            // which let a far dense mass beat a near sparse one ~9-18x).
            double score = WalkTargetPolicy.score(cluster, dist);
            // Top-down: clusters below the feet are a one-way trip (the mass
            // left above may become unclimbable), so the floor is walked to
            // last. Clusters so high their base can't be worked from the
            // ground are docked too — straight-line walking can't scale them.
            if (pos.getY() < playerPos.getY()) {
                score -= (playerPos.getY() - pos.getY()) * 1.5;
            } else if (pos.getY() > playerPos.getY() + 2) {
                score -= (pos.getY() - playerPos.getY() - 2) * 2.0;
            }

            if (score > fallbackScore) {
                fallbackScore = score;
                fallback = pos;
            }
            if (WalkTargetPolicy.viable(cluster)) {
                if (score > bestScore) {
                    bestScore = score;
                    best = pos;
                }
                if (pos.getY() <= playerPos.getY() && score > bestNoJumpScore) {
                    bestNoJumpScore = score;
                    bestNoJump = pos;
                }
            }
        }

        // No real mass anywhere — take the best straggler so it still gets mined
        // instead of idling. Otherwise prefer a real mass. `walkTargetViable`
        // records which case this is for the Sweep straggler-abandonment gate.
        walkTargetViable = best != null;
        if (best == null) return fallback;

        // Prefer no-jump clusters unless they are clearly worse
        if (!allowJump.get() && bestNoJump != null && bestNoJumpScore >= bestScore - 4.0) {
            best = bestNoJump;
        }
        return best;
    }

    private boolean hasAirNeighbor(BlockPos pos) {
        if (mc.world == null) return true;
        for (Direction d : Direction.values()) {
            if (mc.world.getBlockState(pos.offset(d)).isAir()) return true;
        }
        return false;
    }

    private void findNextTarget() {
        nextTarget = null;
        if (mc.player == null || mc.world == null || targetBlock == null) return;

        Vec3d eyePos = mc.player.getEyePos();
        BlockPos playerPos = mc.player.getBlockPos();
        double rangeSq = range.get() * range.get();
        double bestDistSq = Double.MAX_VALUE;

        for (BlockPos pos : blocksToMine) {
            if (pos.equals(targetBlock)) continue;

            Vec3d blockCenter = Vec3d.ofCenter(pos);
            double distSq = eyePos.squaredDistanceTo(blockCenter);
            if (distSq > rangeSq || distSq >= bestDistSq) continue;

            BlockEval e = evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0) continue;
            if (!e.accessible) continue;
            if (!reachableFromEye(pos)) continue;

            nextTarget = pos;
            bestDistSq = distSq;
        }
    }

    // =========================================================================
    // Unified Movement
    // =========================================================================

    private void moveToward(BlockPos target) {
        if (mc.player == null || mc.world == null || mc.options == null) return;

        BlockPos playerPos = mc.player.getBlockPos();
        double dx = target.getX() + 0.5 - mc.player.getX();
        double dz = target.getZ() + 0.5 - mc.player.getZ();
        double horizontalDist = Math.sqrt(dx * dx + dz * dz);

        // Already close enough - use small threshold so we get close enough for mining
        if (horizontalDist < 0.5) {
            mc.options.forwardKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
            mc.options.sprintKey.setPressed(false);
            return;
        }

        // Pre-rotate toward the target heading via the frame driver, and hold
        // forward until the body is roughly aligned so we never crab sideways.
        float targetYaw = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
        float walkPitch = WalkMath.computeWalkPitch(mc.player.getEyeY(), target.getY() + 1.0, horizontalDist);
        turnTowardWalk(targetYaw, walkPitch);

        if (!WalkMath.facingHeading(mc.player.getYaw(), targetYaw, 30f)) {
            mc.options.forwardKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
            mc.options.sprintKey.setPressed(false);
            return;
        }

        // Check for obstacles
        BlockPos inFront = playerPos.offset(mc.player.getHorizontalFacing());
        BlockState frontState = mc.world.getBlockState(inFront);
        boolean blocked = (!frontState.isAir() && frontState.isSolidBlock(mc.world, inFront))
            || mc.player.horizontalCollision;

        if (blocked) {
            mc.options.forwardKey.setPressed(false);
            mc.options.sprintKey.setPressed(false);

            // Try to strafe around obstacle
            BlockPos leftPos = playerPos.offset(mc.player.getHorizontalFacing().rotateYCounterclockwise());
            BlockPos rightPos = playerPos.offset(mc.player.getHorizontalFacing().rotateYClockwise());
            boolean leftOpen = mc.world.getBlockState(leftPos).isAir() && mc.world.getBlockState(leftPos.up()).isAir();
            boolean rightOpen = mc.world.getBlockState(rightPos).isAir() && mc.world.getBlockState(rightPos.up()).isAir();

            if (leftOpen && !rightOpen) {
                mc.options.leftKey.setPressed(true);
                mc.options.rightKey.setPressed(false);
            } else if (rightOpen && !leftOpen) {
                mc.options.leftKey.setPressed(false);
                mc.options.rightKey.setPressed(true);
            } else if (leftOpen) {
                boolean goLeft = (System.currentTimeMillis() / 500) % 2 == 0;
                mc.options.leftKey.setPressed(goLeft);
                mc.options.rightKey.setPressed(!goLeft);
            } else {
                mc.options.backKey.setPressed(true);
            }

            // Jump over obstacle only if allowed and possible
            if (allowJump.get() && mc.player.isOnGround()) {
                boolean solidInFront = !frontState.isAir();
                boolean airAbove = mc.world.getBlockState(inFront.up()).isAir()
                    && mc.world.getBlockState(inFront.up(2)).isAir();
                mc.options.jumpKey.setPressed(solidInFront && airAbove);
            } else {
                mc.options.jumpKey.setPressed(false);
            }
            return;
        }

        // Clear strafe keys when moving forward
        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
        mc.options.backKey.setPressed(false);

        // Walk forward
        mc.options.forwardKey.setPressed(true);
        mc.options.sprintKey.setPressed(allowSprint.get());
        mc.options.jumpKey.setPressed(false);

        // Sneak if configured
        if (useSneak.get()) {
            mc.options.sneakKey.setPressed(true);
        }
    }

    // =========================================================================
    // Pathfinding
    // =========================================================================

    /** Returns whether a break adjacent to the remaining path happened since the
     *  last check, clearing the flag so it is only consumed once per event. */
    private boolean consumeBrokeNearPathFlag() {
        boolean b = brokeNearPath;
        brokeNearPath = false;
        return b;
    }

    private void handlePathfinding(BlockPos target) {
        if (mc.player == null) return;

        BlockPos playerPos = mc.player.getBlockPos();
        Vec3d eyePos = mc.player.getEyePos();
        double rangeSq = range.get() * range.get();
        double miningDistSq = miningDistance.get() * miningDistance.get();

        // Count reachable blocks within mining distance
        int blocksWithinMiningDist = 0;
        for (BlockPos block : blocksToMine) {
            Vec3d blockCenter = Vec3d.ofCenter(block);
            double distSq = eyePos.squaredDistanceTo(blockCenter);
            if (distSq <= miningDistSq && distSq <= rangeSq && reachableFromEye(block)) {
                blocksWithinMiningDist++;
            }
        }

        // If we have reachable blocks, check minBlocksToMove threshold
        if (blocksWithinMiningDist > 0) {
            if (initialBlocksInRange == 0) initialBlocksInRange = blocksWithinMiningDist;

            double remainingPercent = (blocksWithinMiningDist * 100.0) / Math.max(initialBlocksInRange, 1);
            if (remainingPercent > (100.0 - minBlocksToMove.get())) {
                // Still mining - stop moving
                if (pathExecutor != null && pathExecutor.isActive()) {
                    pathExecutor.stop();
                    pathExecutor.releaseAllKeys();
                } else {
                    // The direct-reposition fast-path drives movement via
                    // moveToward with the executor stopped, so its forward/sprint
                    // keys are not the executor's to release — clear them here, or
                    // the player keeps walking while we mean to hold and mine.
                    releaseAllKeys();
                }
                return;
            }
            initialBlocksInRange = 0;
        } else {
            initialBlocksInRange = 0;
        }

        // Trivial reposition on simple terrain: walk straight there this tick,
        // skipping the off-thread route round-trip + pathCooldown that make a
        // one-step hop feel sluggish. Far / obstructed / steep targets fall
        // through to the A* path below unchanged.
        if (tryDirectReposition(target)) return;

        // Cooldown between path calculations
        if (pathCooldown > 0) {
            pathCooldown--;
            if (pathExecutor != null && pathExecutor.isActive()) {
                PathExecutor.MovementInput input = pathExecutor.tick();
                applyPathfindingMovement(input);
            } else {
                // No path is executing during the cooldown (post-failure/stuck or
                // waiting on the next search) — creep straight toward the target
                // instead of standing frozen, so the approach never dead-times.
                moveToward(target);
            }
            return;
        }

        // Fall back to simple movement after too many failures
        if (pathFailures >= MAX_PATH_FAILURES) {
            moveToward(target);
            // Exponential backoff: 10 * 2^failures ticks
            pathCooldown = Math.min(10 * (1 << pathFailures), 80);
            pathFailures = 0;
            return;
        }

        // Stuck detection
        boolean stuck = pathExecutor != null && pathExecutor.isActive() && pathExecutor.isStuck();
        if (stuck) {
            pathExecutor.stop();
            pathExecutor.releaseAllKeys();
            pathFailures++;
            pathCooldown = 10;
            return;
        }

        // Recompute only on a real trigger (target changed, obstacle broke near the
        // path, stuck, or no active path); otherwise reuse the path already in flight.
        boolean targetChanged = PathReuse.targetChanged(lastRequestedTarget, target);
        boolean noActivePath = pathExecutor == null || !pathExecutor.isActive();
        boolean brokeNearPath = consumeBrokeNearPathFlag();

        if (targetChanged) {
            pathFailures = 0;
            // A search still running for the previous target is now stale — cancel
            // it so the worker frees up for the new one instead of finishing a
            // route we will discard on the generation guard anyway.
            if (pathService != null) {
                pathService.bumpGeneration();
                pathService.requestStop();
            }
        }

        if (PathReuse.shouldRecompute(targetChanged, brokeNearPath, stuck, noActivePath)) {
            calculatePath(target);
        }

        // Execute path
        if (pathExecutor != null && pathExecutor.isActive()) {
            PathExecutor.MovementInput input = pathExecutor.tick();
            applyPathfindingMovement(input);
        } else {
            // The async search just submitted above has not fed the executor yet
            // (initial start after IDLE, right after a path completed, or after a
            // stuck-stop): rather than stand frozen for the worker round-trip plus
            // an mc.execute hop, creep straight toward the target this tick. The
            // executor overrides this within a few ticks once applyPathResult sets
            // the path. Same degraded-mode call as the max-path-failures fallback.
            moveToward(target);
        }
    }

    /**
     * Instant reposition on trivial terrain. When the stand spot for
     * {@code target} is one flat step away or a single block up/down and the
     * straight corridor to it is clear, walk there this tick with simple
     * movement — skipping the off-thread stand-spot search, A*, and pathCooldown
     * that make a one-step hop feel sluggish. Only fires while WALKING (the
     * RETURNING target is a raw stand position, not a block to find a spot for).
     * Returns true when it drove movement this tick (caller returns); false to
     * fall through to the normal off-thread pathfinding.
     */
    private boolean tryDirectReposition(BlockPos target) {
        if (mc.player == null || mc.world == null) return false;
        if (state != MinerState.WALKING) return false;

        // Cheap pre-gate on the TARGET so we never run the (main-thread)
        // stand-spot search for a far cluster just to reject it — that is the
        // cost the off-thread route computation exists to avoid.
        double tdx = target.getX() + 0.5 - mc.player.getX();
        double tdz = target.getZ() + 0.5 - mc.player.getZ();
        double preGate = range.get() + 2.0;
        if (tdx * tdx + tdz * tdz > preGate * preGate) return false;

        BlockPos spot = miningSpotFor(target);
        if (spot == null) return false;

        BlockPos playerPos = mc.player.getBlockPos();
        double sdx = spot.getX() + 0.5 - mc.player.getX();
        double sdz = spot.getZ() + 0.5 - mc.player.getZ();
        double spotHorizSq = sdx * sdx + sdz * sdz;
        if (!DirectRepositionPolicy.isTrivial(playerPos.getY(), spot.getY(),
                spotHorizSq, DIRECT_REPOSITION_MAX_SQ)) {
            return false;
        }

        if (!directCorridorClear(playerPos, spot)) return false;

        // Trivial hop: drop any A* follow and walk straight there this tick.
        if (pathExecutor != null && pathExecutor.isActive()) {
            pathExecutor.stop();
            pathExecutor.releaseAllKeys();
        }
        // Don't let a later genuine recompute be suppressed as "same target":
        // clear the last requested target so the next non-trivial tick issues a
        // fresh search for this block.
        lastRequestedTarget = null;
        moveToward(spot);
        return true;
    }

    /**
     * Whether the straight horizontal line from {@code from} to {@code to} is
     * walkable: every sampled intermediate column has passable body space (feet
     * and head) at the higher of the two feet levels, where the body actually
     * passes before any single-block drop. Conservative — any blocked column
     * returns false so the caller falls back to A*.
     */
    private boolean directCorridorClear(BlockPos from, BlockPos to) {
        if (mc.world == null) return false;
        int dx = to.getX() - from.getX();
        int dz = to.getZ() - from.getZ();
        int steps = Math.max(Math.abs(dx), Math.abs(dz));
        if (steps == 0) return true; // same column
        int bodyY = Math.max(from.getY(), to.getY());
        for (int i = 1; i <= steps; i++) {
            int cx = from.getX() + Math.round((float) dx * i / steps);
            int cz = from.getZ() + Math.round((float) dz * i / steps);
            BlockPos feet = new BlockPos(cx, bodyY, cz);
            if (!ru.smole.addon.pathfinder.MovementHelper.canWalkThrough(mc.world, feet)) return false;
            if (!ru.smole.addon.pathfinder.MovementHelper.canWalkThrough(mc.world, feet.up())) return false;
        }
        return true;
    }

    private void calculatePath(BlockPos target) {
        if (mc.player == null || mc.world == null || pathfinder == null || pathService == null) return;
        // One search at a time: the PathExecutor keeps following the current path
        // while the next is computed, so we never block the tick waiting.
        if (pathService.isBusy()) return;

        BlockPos playerPos = mc.player.getBlockPos();
        Vec3d eyePos = mc.player.getEyePos();

        // Fast MAIN-THREAD accept: already standing at the cached mining spot and
        // the target is in reach — no search, no snapshot, no worker hop.
        BlockPos cachedSpot = standSpotTarget != null && standSpotTarget.equals(target) ? standSpotCache : null;
        if (cachedSpot != null && playerPos.getSquaredDistance(cachedSpot) < 2
                && eyePos.squaredDistanceTo(Vec3d.ofCenter(target)) <= range.get() * range.get()
                && reachableFromEye(target)) {
            pathFailures = 0;
            return;
        }

        // Capture the world (immutable chunk refs) + every scalar the worker needs
        // ON THE MAIN THREAD. The submitted job must never touch mc.world/mc.player.
        ChunkSnapshot snap = ChunkSnapshot.capture((ClientWorld) mc.world, playerPos, pathfindChunkRadius());
        double rangeVal = range.get();
        double miningDistanceVal = miningDistance.get();
        boolean smooth = smoothPath.get();
        int gen = pathService.bumpGeneration();
        final BlockPos fTarget = target, fPlayer = playerPos;
        final Vec3d fEye = eyePos;

        // Record the target this search is FOR: until it changes, the per-tick
        // recompute decision (PathReuse#targetChanged) must not cancel/re-issue
        // this in-flight search, so a multi-tick search can run to completion.
        lastRequestedTarget = target;

        pathService.submit(() -> {
            try {
                BlockStateAccessor a = new BlockStateAccessor(snap);
                WorldPathAccess access = new WorldPathAccess(a);
                BlockPos spot = findMiningPosition(a, access, fPlayer, fEye, fTarget, rangeVal, miningDistanceVal);
                if (spot == null) spot = findNearestSafePosition(access, fPlayer, fTarget);
                final BlockPos fSpot = spot;
                List<BlockPos> path = (spot == null) ? null
                    : pathfinder.findPath(access, fPlayer, spot, pathService::isStopRequested);
                final List<BlockPos> fPath = (path != null && smooth) ? pathfinder.smoothPath(access, path) : path;
                mc.execute(() -> applyPathResult(gen, fTarget, fSpot, fPath));
            } catch (Throwable t) {
                // A swallowed worker exception would look like a silent path failure
                // forever — surface it instead.
                SmoleAddon.LOG.error("SuperMiner off-thread path computation failed", t);
            }
        });
    }

    /**
     * Apply an off-thread route result on the CLIENT THREAD. All mutations of the
     * stand-spot cache, executor path and failure/cooldown counters happen here —
     * never on the worker. Stale results (target changed / module toggled since
     * the search started) are dropped via the generation guard.
     */
    private void applyPathResult(int gen, BlockPos target, BlockPos spot, List<BlockPos> path) {
        if (pathService == null || !pathService.isCurrent(gen)) return; // stale: target changed or deactivated
        if (pathExecutor == null) return;

        if (spot == null) {
            // Nowhere to stand that this block is minable from - drop the whole
            // scored cluster, not just this column: a column-only exclusion lets
            // findWalkTarget immediately re-nominate an adjacent block of the same
            // unworkable mass, submit another doomed search, and fixate here for a
            // string of pathCooldown idles. Excluding the neighbourhood the scan
            // scores on moves selection to a different mass (matches giveUpWalk).
            excludeWalkCluster(target);
            pathCooldown = 10;
            return;
        }

        if (path != null && !path.isEmpty()) {
            standSpotTarget = target;
            standSpotCache = spot;
            pathExecutor.setPath(path);
            pathFailures = 0;
            pathCooldown = 3;
        } else {
            pathFailures++;
            pathCooldown = 10;
        }
    }

    /**
     * Chunk radius to snapshot around the player before pathfinding: covers the
     * {@code range * 3} search reach used elsewhere plus slack for the
     * stand-spot scan box, converted from blocks to chunks.
     */
    private int pathfindChunkRadius() {
        return Math.max(2, (int) Math.ceil((range.get() * 3 + 16) / 16.0));
    }

    private void applyPathfindingMovement(PathExecutor.MovementInput input) {
        if (mc.options == null || mc.player == null) return;

        PathExecutor.MovementInput adjusted = new PathExecutor.MovementInput();
        adjusted.forward = input.forward;
        adjusted.strafe = input.strafe;
        adjusted.jump = allowJump.get() && input.jump;
        adjusted.sprint = input.sprint;
        pathExecutor.applyMovement(adjusted);

        // The executor steers relative to the body; somebody has to actually
        // turn the body toward the waypoint — this was the missing piece that
        // made path following walk off course. Skip the turn on the tick the
        // path finishes: tick() then returns a default input (targetYaw 0).
        if (pathExecutor.isActive()) {
            turnTowardWalk(input.predictedYaw, input.targetPitch);
        }

        if (useSneak.get()) {
            mc.options.sneakKey.setPressed(true);
        }
    }

    /** Bounded-speed body turn used while WALKING/RETURNING (independent of the
     *  `rotate` setting): the tick sets the follow target + rate, the frame
     *  handler applies it smoothly. */
    private void turnTowardWalk(float targetYaw, float targetPitch) {
        // Cap the cruise at max-turn-speed, the same ceiling the mining turn
        // respects. Without it the walk FOLLOW whips at rotationSpeed*20*1.5
        // (750 deg/s by default) — ~3x the softened mining speed — so leaving a
        // block to face another target snapped where the mining sweeps were
        // gentle. 0 = no cap (old fast turn).
        float cruise = RotationController.cappedCruise(
            rotationSpeed.get().floatValue() * 20f * WALK_TURN_MULTIPLIER, maxTurnSpeed.get());
        // Anchor a fresh walk turn to the LIVE look. rot's follow anchor only
        // advances while walking (applyRotationFrame samples it); across a MINING
        // stretch it freezes at the mining-entry heading while the sweep drives
        // the real head far away. Starting follow from that stale anchor snapped
        // the view to a random side for one frame before easing to the path — the
        // "flick to the side on a new path". followFrom re-anchors on REST->FOLLOW
        // only, so an in-progress walk turn keeps easing uninterrupted.
        rot.followFrom(cruise, mc.player.getYaw(), mc.player.getPitch());
        rotTargetYaw = targetYaw;
        rotTargetPitch = targetPitch;
        driveRotation = true;
    }

    // =========================================================================
    // Mining Actions
    // =========================================================================

    /** Whether the block under the crosshair right now is one we're allowed to
     *  mine (present in the scanned, filtered mine set). The break key is gated
     *  on this so a Whitelist user never breaks a non-listed block that the
     *  humanized head grazes between targets. */
    private boolean crosshairOnWantedBlock() {
        BlockPos cb = getCrosshairBlock();
        return cb != null && blocksToMineSet.contains(cb);
    }

    private void mineBlockHold(boolean shouldHold) {
        if (mc.player == null || mc.world == null) return;

        // Never break a block that isn't in the mine list. Vanilla breaks
        // whatever the crosshair rests on, and the humanized head can graze a
        // non-whitelisted neighbour mid-sweep — so in Whitelist mode it could
        // break the wrong block. Gate the actual key on the crosshair block being
        // one we want. Releasing here only happens while the crosshair is OFF a
        // wanted block, so it never resets vanilla progress on a real target.
        if (shouldHold && !crosshairOnWantedBlock()) {
            shouldHold = false;
        }

        if (shouldHold) {
            // Handle hold reset
            if (holdReset.get() && mineMode.get() == MineMode.Hold) {
                holdResetTimer++;
                int resetIntervalTicks = (int) (holdResetInterval.get() * 20);

                if (isInResetPause) {
                    resetPauseTicks++;
                    if (resetPauseTicks >= 2) {
                        isInResetPause = false;
                        resetPauseTicks = 0;
                        setAttackKeyPressed(true);
                        attackKeyPressed = true;
                    }
                    return;
                }

                if (holdResetTimer >= resetIntervalTicks) {
                    holdResetTimer = 0;
                    isInResetPause = true;
                    setAttackKeyPressed(false);
                    attackKeyPressed = false;
                    return;
                }
            }

            // AutoClicker-style hold: drive the vanilla attack key down every
            // tick and let vanilla's own continuous block-breaking handle it —
            // as the crosshair sweeps, vanilla breaks whatever block it lands
            // on and grazes neighbours. No timesPressed bump: that fires an
            // extra doAttack swing per press which reads as a discrete click on
            // a server; a purely held key is a clean hold, not a peck.
            mc.options.attackKey.setPressed(true);
            attackKeyPressed = true;
        } else {
            if (attackKeyPressed) {
                setAttackKeyPressed(false);
                attackKeyPressed = false;
            }
            holdResetTimer = 0;
            isInResetPause = false;
            resetPauseTicks = 0;
        }
    }

    /**
     * Adaptive break: classify the committed target, ask the cadence controller
     * what a human would do this tick, and drive the existing key primitives.
     * Timing stays vanilla — HOLD keeps the attack key down and vanilla accumulates
     * break progress; TAP registers a single click for instant blocks; WAIT lifts
     * the key during reaction delay / inter-block pause / waiting to land.
     */
    private void tickAdaptiveBreak() {
        // Did the block we were breaking last tick disappear (break) this tick?
        boolean blockJustBroke = false;
        if (breakTargetId != BreakCadenceController.NO_TARGET) {
            BlockPos prev = BlockPos.fromLong(breakTargetId);
            Block nowType = mc.world.getBlockState(prev).getBlock();
            if (nowType != breakTargetType) blockJustBroke = true;
        }

        long targetId = targetBlock != null
            ? targetBlock.asLong() : BreakCadenceController.NO_TARGET;

        boolean onGround = mc.player.isOnGround();
        BreakTier tier = BreakTier.MULTI_TICK;
        if (targetBlock != null) {
            BlockState ts = mc.world.getBlockState(targetBlock);
            float delta = ts.calcBlockBreakingDelta(mc.player, mc.world, targetBlock);
            tier = BreakTiming.classify(delta, onGround).tier();
        }

        BreakCadenceController.Config cfg = new BreakCadenceController.Config(
            humanize.get(), 0, reactionDelay.get(), 0, interBlockPause.get(),
            TAP_SETTLE_TICKS, maxAirborneWait.get());

        // Airborne mining stays a last resort: we never force it here. The
        // controller's own max-airborne-wait timeout is the "eventually mine in
        // the air" fallback when the player cannot get back on the ground.
        boolean allowAirborneBreak = false;

        BreakAction action = cadence.tick(cfg, targetId, tier, onGround,
            allowAirborneBreak, blockJustBroke, crosshairOnTarget);
        switch (action) {
            case HOLD -> mineBlockHold(true);
            case WAIT -> mineBlockHold(false);
            case TAP -> tapOnce(targetBlock);
        }

        // Remember the current target's identity for next-tick break detection.
        if (targetBlock != null) {
            breakTargetId = targetBlock.asLong();
            breakTargetType = mc.world.getBlockState(targetBlock).getBlock();
        } else {
            breakTargetId = BreakCadenceController.NO_TARGET;
            breakTargetType = null;
        }
    }

    /**
     * Register exactly one left-click (one {@code doAttack}) at the target,
     * self-guarded by {@link #tapCooldown} so calling it every tick still yields at
     * most one human-paced tap per settle window. Does not hold the key, so no
     * release bookkeeping is needed.
     */
    private void tapOnce(BlockPos pos) {
        if (pos == null || mc.player == null || mc.world == null) return;
        if (tapCooldown > 0) return;
        // A tap registers a click on whatever the crosshair hits — only allow it
        // when that block is one we want (same guard as the hold path).
        if (!crosshairOnWantedBlock()) return;
        KeyBinding attackKey = mc.options.attackKey;
        IKeyBindingAccessor accessor = (IKeyBindingAccessor) attackKey;
        accessor.setTimesPressed(accessor.getTimesPressed() + 1);
        tapCooldown = TAP_SETTLE_TICKS;
    }

    private void setAttackKeyPressed(boolean pressed) {
        KeyBinding attackKey = mc.options.attackKey;
        if (pressed) {
            if (!attackKey.isPressed()) {
                IKeyBindingAccessor accessor = (IKeyBindingAccessor) attackKey;
                accessor.setTimesPressed(accessor.getTimesPressed() + 1);
            }
            attackKey.setPressed(true);
        } else {
            attackKey.setPressed(false);
        }
    }

    // =========================================================================
    // Layer Mining
    // =========================================================================

    private void handleLayerProgression() {
        if (mc.player == null) return;

        // Recalculate layer if player is far from current one
        recalculateLayerIfNeeded();
        if (layerRestartCooldown > 0) layerRestartCooldown--;

        if (blocksToMine.isEmpty()) {
            if (tryNextLayer()) {
                scanBlocks();
                scanTicks = 0;
            } else {
                restartFromClosestLayer();
            }
        } else {
            // "Workable", not merely "reachable": a reachable-but-unmineable
            // block (floor vetoed by the dig-down rule, wrong tool) must still
            // count as stuck so the layer advances instead of hanging.
            boolean hasWorkable = hasMineableCandidate();
            if (!hasWorkable) {
                layerStuckCounter++;
                if (layerStuckCounter >= LAYER_STUCK_THRESHOLD) {
                    if (tryNextLayer()) {
                        scanBlocks();
                        scanTicks = 0;
                    } else {
                        restartFromClosestLayer();
                    }
                    layerStuckCounter = 0;
                }
            } else {
                layerStuckCounter = 0;
            }
        }
    }

    /**
     * The nearest layer that still contains mineable blocks (nearest empty
     * layer as a last resort, so callers always get a valid index). Plain
     * nearest-by-Y stranded the module after it finished the bottom: the
     * closest layer was the empty one it was standing in, while untouched
     * upper layers waited forever.
     */
    private int closestLayerToPlayer() {
        if (mc.player == null || !useArea.get() || !layerMining.get()) return 0;

        int playerY = mc.player.getBlockPos().getY();
        int totalLayers = getTotalLayers();
        Integer[] order = new Integer[totalLayers];
        for (int i = 0; i < totalLayers; i++) order[i] = i;
        java.util.Arrays.sort(order, Comparator.comparingInt(layer -> {
            int[] bounds = getLayerBounds(layer);
            if (playerY < bounds[0]) return bounds[0] - playerY + 5; // penalty for above
            if (playerY > bounds[1]) return playerY - bounds[1];
            return 0;
        }));

        for (int layer : order) {
            if (layerHasBlocks(layer)) return layer;
        }
        return order[0];
    }

    /** Whether any block in the layer passes the mining filter — early-outs
     *  on the first match, so full-area cost is paid only for spent layers. */
    private boolean layerHasBlocks(int layerIndex) {
        if (mc.world == null) return false;

        int[] bounds = getLayerBounds(layerIndex);
        int minX = Math.min(pos1.get().getX(), pos2.get().getX());
        int maxX = Math.max(pos1.get().getX(), pos2.get().getX());
        int minZ = Math.min(pos1.get().getZ(), pos2.get().getZ());
        int maxZ = Math.max(pos1.get().getZ(), pos2.get().getZ());
        BlockPos.Mutable pos = new BlockPos.Mutable();

        for (int y = bounds[0]; y <= bounds[1]; y++) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    pos.set(x, y, z);
                    BlockState state = mc.world.getBlockState(pos);
                    if (state.isAir()) continue;
                    if (state.getHardness(mc.world, pos) < 0) continue;
                    Block block = state.getBlock();
                    if (listMode.get() == ListMode.Whitelist && !whitelist.get().contains(block)) continue;
                    if (listMode.get() == ListMode.Blacklist && blacklist.get().contains(block)) continue;
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Layers only ever advance downward, so once the last one is consumed the
     * module would stand forever even after the server regenerates the mine.
     * When there is nothing left to progress to, restart from the nearest
     * layer that still has blocks (a no-op unless the index actually changes;
     * the cooldown stops rescan churn while the area is genuinely finished).
     */
    private void restartFromClosestLayer() {
        if (mc.player == null || !useArea.get() || !layerMining.get()) return;
        if (layerRestartCooldown > 0) return;

        int bestLayer = closestLayerToPlayer();
        if (bestLayer == currentLayerIndex) return;

        layerRestartCooldown = 100;
        currentLayerIndex = bestLayer;
        initialBlocksInRange = 0;
        layerStuckCounter = 0;
        walkExclusions.clear();
        walkTargetCached = null;
        scanBlocks();
        scanTicks = 0;
    }

    private void recalculateLayerIfNeeded() {
        if (mc.player == null || !useArea.get() || !layerMining.get()) return;

        int playerY = mc.player.getBlockPos().getY();
        int[] currentBounds = getCurrentLayerBounds();
        if (currentBounds == null) return;

        int distanceToLayer;
        if (playerY < currentBounds[0]) distanceToLayer = currentBounds[0] - playerY;
        else if (playerY > currentBounds[1]) distanceToLayer = playerY - currentBounds[1];
        else distanceToLayer = 0;

        // Re-pick the layer as soon as the player is clearly off it (mine
        // reset teleports, falls): the old fixed threshold of 10 blocks left
        // shallow mines stuck on a buried stale layer with nothing workable.
        if (distanceToLayer > Math.max(4, layerHeight.get() + 2)) {
            int bestLayer = closestLayerToPlayer();
            if (bestLayer != currentLayerIndex) {
                currentLayerIndex = bestLayer;
                initialBlocksInRange = 0;
                layerStuckCounter = 0;
                walkExclusions.clear();
                walkTargetCached = null;
                scanBlocks();
                scanTicks = 0;
            }
        }
    }

    private boolean tryNextLayer() {
        if (!useArea.get() || !layerMining.get()) return false;
        int nextLayer = currentLayerIndex + 1;
        if (nextLayer < getTotalLayers()) {
            currentLayerIndex = nextLayer;
            initialBlocksInRange = 0;
            layerStuckCounter = 0;
            walkExclusions.clear();
            walkTargetCached = null;
            return true;
        }
        return false;
    }

    private int getTotalLayers() {
        int minY = Math.min(pos1.get().getY(), pos2.get().getY());
        int maxY = Math.max(pos1.get().getY(), pos2.get().getY());
        int totalHeight = maxY - minY + 1;
        return (int) Math.ceil((double) totalHeight / layerHeight.get());
    }

    private int[] getCurrentLayerBounds() {
        if (!useArea.get() || !layerMining.get()) return null;
        int totalLayers = getTotalLayers();
        if (currentLayerIndex >= totalLayers) currentLayerIndex = totalLayers - 1;
        return getLayerBounds(currentLayerIndex);
    }

    private int[] getLayerBounds(int layerIndex) {
        int minY = Math.min(pos1.get().getY(), pos2.get().getY());
        int maxY = Math.max(pos1.get().getY(), pos2.get().getY());
        int lHeight = layerHeight.get();

        int layerMinY, layerMaxY;
        if (topToBottom.get()) {
            layerMaxY = maxY - (layerIndex * lHeight);
            layerMinY = Math.max(minY, layerMaxY - lHeight + 1);
        } else {
            layerMinY = minY + (layerIndex * lHeight);
            layerMaxY = Math.min(maxY, layerMinY + lHeight - 1);
        }
        return new int[]{layerMinY, layerMaxY};
    }

    // =========================================================================
    // Area Helpers
    // =========================================================================

    private boolean isInsideMiningArea(BlockPos pos) {
        if (!useArea.get()) return true;
        int minX = Math.min(pos1.get().getX(), pos2.get().getX());
        int minY = Math.min(pos1.get().getY(), pos2.get().getY());
        int minZ = Math.min(pos1.get().getZ(), pos2.get().getZ());
        int maxX = Math.max(pos1.get().getX(), pos2.get().getX());
        int maxY = Math.max(pos1.get().getY(), pos2.get().getY());
        int maxZ = Math.max(pos1.get().getZ(), pos2.get().getZ());
        return pos.getX() >= minX && pos.getX() <= maxX
            && pos.getY() >= minY && pos.getY() <= maxY
            && pos.getZ() >= minZ && pos.getZ() <= maxZ;
    }

    private double getDistanceToArea(BlockPos pos) {
        if (!useArea.get()) return 0;
        int minX = Math.min(pos1.get().getX(), pos2.get().getX());
        int minY = Math.min(pos1.get().getY(), pos2.get().getY());
        int minZ = Math.min(pos1.get().getZ(), pos2.get().getZ());
        int maxX = Math.max(pos1.get().getX(), pos2.get().getX());
        int maxY = Math.max(pos1.get().getY(), pos2.get().getY());
        int maxZ = Math.max(pos1.get().getZ(), pos2.get().getZ());

        int nearestX = MathHelper.clamp(pos.getX(), minX, maxX);
        int nearestY = MathHelper.clamp(pos.getY(), minY, maxY);
        int nearestZ = MathHelper.clamp(pos.getZ(), minZ, maxZ);

        double dx = pos.getX() - nearestX;
        double dy = pos.getY() - nearestY;
        double dz = pos.getZ() - nearestZ;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private BlockPos getAreaCenter() {
        if (!useArea.get()) return null;
        int cx = (pos1.get().getX() + pos2.get().getX()) / 2;
        int cy = (pos1.get().getY() + pos2.get().getY()) / 2;
        int cz = (pos1.get().getZ() + pos2.get().getZ()) / 2;
        return new BlockPos(cx, cy, cz);
    }

    private BlockPos findReturnTarget(BlockPos playerPos) {
        if (mc.world == null) return null;

        int minX = Math.min(pos1.get().getX(), pos2.get().getX());
        int minY = Math.min(pos1.get().getY(), pos2.get().getY());
        int minZ = Math.min(pos1.get().getZ(), pos2.get().getZ());
        int maxX = Math.max(pos1.get().getX(), pos2.get().getX());
        int maxY = Math.max(pos1.get().getY(), pos2.get().getY());
        int maxZ = Math.max(pos1.get().getZ(), pos2.get().getZ());

        BlockPos nearestValid = null;
        double nearestDist = Double.MAX_VALUE;

        for (int y = minY; y <= maxY; y++) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!ru.smole.addon.pathfinder.MovementHelper.isSafeToStandAt(mc.world, pos)) continue;

                    double dist = playerPos.getSquaredDistance(pos);
                    if (dist < nearestDist) {
                        nearestDist = dist;
                        nearestValid = pos;
                    }
                }
            }
        }
        return nearestValid;
    }

    private BlockPos findMiningPosition(BlockPos target) {
        if (mc.world == null || mc.player == null) return null;

        double targetDistance = miningDistance.get();
        double maxRange = range.get() - 0.3;         // range min is 1 -> maxRange >= 0.7 > 0
        double maxRangeSq = maxRange * maxRange;
        BlockPos playerPos = mc.player.getBlockPos();

        BlockPos bestPos = null;
        double bestScore = Double.MAX_VALUE;
        int searchRadius = Math.max((int) Math.ceil(targetDistance) + 2, (int) Math.ceil(maxRange));
        Vec3d targetCenter = Vec3d.ofCenter(target);
        int tx = target.getX(), ty = target.getY(), tz = target.getZ();
        int px = playerPos.getX(), py = playerPos.getY(), pz = playerPos.getZ();

        for (int dx = -searchRadius; dx <= searchRadius; dx++) {
            for (int dz = -searchRadius; dz <= searchRadius; dz++) {
                int hSq = dx * dx + dz * dz;
                if (hSq > maxRangeSq) continue;      // whole column out of reach
                // -4: blocks 3-4 above the feet are minable from below, so
                // stand spots that far down are legal. Every spot must pass
                // the same accessibility rule MINING uses, or we would walk
                // somewhere the block cannot actually be worked from.
                for (int dy = -4; dy <= 2; dy++) {
                    double distSq = hSq + (double) dy * dy;
                    if (distSq > maxRangeSq || distSq < 0.25) continue;
                    double distToTarget = Math.sqrt(distSq);

                    // Score is pure geometry; gate the reachability raycast (and
                    // the accessibility/stand checks) on it beating the incumbent.
                    int ddx = tx + dx - px, ddy = ty + dy - py, ddz = tz + dz - pz;
                    double playerDistSq = (double) ddx * ddx + (double) ddy * ddy + (double) ddz * ddz;
                    double distanceDiff = Math.abs(distToTarget - targetDistance);
                    double score = distanceDiff * 10.0 + Math.sqrt(playerDistSq) * 0.5 + Math.abs(ddy) * 3.0;
                    if (score >= bestScore) continue;

                    BlockPos pos = target.add(dx, dy, dz);
                    if (!isBlockAccessible(pos, target)) continue;
                    if (!ru.smole.addon.pathfinder.MovementHelper.isSafeToStandAt(mc.world, pos)) continue;

                    Vec3d potentialEyePos = new Vec3d(pos.getX() + 0.5, pos.getY() + 1.62, pos.getZ() + 0.5);
                    if (!isBlockReachable(potentialEyePos, targetCenter)) continue;

                    bestScore = score;
                    bestPos = pos;
                    if (distanceDiff < 0.3 && playerDistSq < 4) return bestPos;
                }
            }
        }
        return bestPos;
    }

    // =========================================================================
    // Pure (off-thread) stand-spot search
    //
    // These overloads read the world ONLY through the passed snapshot accessor
    // `a` / `access` and the scalar values captured on the main thread. They
    // touch no mc.* state and mutate no fields, so they are safe to call from the
    // pathfinding worker thread. They must stay side-effect free — in particular
    // they never write standSpotCache/standSpotTarget (applyPathResult does that
    // on the client thread).
    // =========================================================================

    /**
     * Snapshot-based twin of {@link #findMiningPosition(BlockPos)}: the same
     * search box and scoring, but reachability is a single COLLIDER raycast from
     * the candidate eye to the target centre over the immutable snapshot view
     * (see {@link #rayReachesTarget}). {@code range}/{@code miningDistance} are
     * passed in as scalars snapshotted on the main thread.
     */
    private BlockPos findMiningPosition(BlockStateAccessor a, WorldPathAccess access,
                                        BlockPos playerPos, Vec3d eyePos, BlockPos target,
                                        double range, double miningDistance) {
        double targetDistance = miningDistance;
        double maxRange = range - 0.3;               // range min is 1 -> maxRange >= 0.7 > 0
        double maxRangeSq = maxRange * maxRange;

        BlockPos bestPos = null;
        double bestScore = Double.MAX_VALUE;
        int searchRadius = Math.max((int) Math.ceil(targetDistance) + 2, (int) Math.ceil(maxRange));
        Vec3d targetCenter = Vec3d.ofCenter(target);
        int tx = target.getX(), ty = target.getY(), tz = target.getZ();
        int px = playerPos.getX(), py = playerPos.getY(), pz = playerPos.getZ();

        for (int dx = -searchRadius; dx <= searchRadius; dx++) {
            for (int dz = -searchRadius; dz <= searchRadius; dz++) {
                // Whole (dx,dz) column is out of reach when its horizontal offset
                // alone already exceeds maxRange (adding dy only grows distance).
                int hSq = dx * dx + dz * dz;
                if (hSq > maxRangeSq) continue;
                // -4: blocks 3-4 above the feet are minable from below, so stand
                // spots that far down are legal. Every spot must pass the same
                // accessibility rule MINING uses.
                for (int dy = -4; dy <= 2; dy++) {
                    // Squared-distance cull (exact vs the old sqrt compare since
                    // maxRange/0.5 are positive); no sqrt, no BlockPos yet.
                    double distSq = hSq + (double) dy * dy;
                    if (distSq > maxRangeSq || distSq < 0.25) continue;
                    double distToTarget = Math.sqrt(distSq);

                    // The score is pure geometry; the reachability raycast below
                    // is the expensive step. Compute the score first and skip the
                    // whole candidate (raycast + accessibility + stand checks +
                    // the BlockPos allocation) when it cannot beat the incumbent.
                    int ddx = tx + dx - px, ddy = ty + dy - py, ddz = tz + dz - pz;
                    double playerDistSq = (double) ddx * ddx + (double) ddy * ddy + (double) ddz * ddz;
                    double distanceDiff = Math.abs(distToTarget - targetDistance);
                    double score = distanceDiff * 10.0 + Math.sqrt(playerDistSq) * 0.5 + Math.abs(ddy) * 3.0;
                    if (score >= bestScore) continue;

                    BlockPos pos = target.add(dx, dy, dz);
                    if (!isBlockAccessible(pos, target)) continue;
                    if (!access.isSafeToStandAt(pos.getX(), pos.getY(), pos.getZ())) continue;

                    Vec3d potentialEyePos = new Vec3d(pos.getX() + 0.5, pos.getY() + 1.62, pos.getZ() + 0.5);
                    if (!rayReachesTarget(a.view(), potentialEyePos, targetCenter, target, ShapeContext.absent())) continue;

                    bestScore = score;
                    bestPos = pos;
                    if (distanceDiff < 0.3 && playerDistSq < 4) return bestPos;
                }
            }
        }
        return bestPos;
    }

    private BlockPos findNearestSafePosition(WorldPathAccess access, BlockPos playerPos, BlockPos target) {
        BlockPos bestPos = null;
        double bestScore = Double.MAX_VALUE;
        double playerDistToTarget = playerPos.getSquaredDistance(target);
        int px = playerPos.getX(), py = playerPos.getY(), pz = playerPos.getZ();
        int tx = target.getX(), ty = target.getY(), tz = target.getZ();

        for (int dx = -5; dx <= 5; dx++) {
            for (int dz = -5; dz <= 5; dz++) {
                for (int dy = -2; dy <= 2; dy++) {
                    // Cheap arithmetic culls first — only cells nearer the target
                    // than the player, with a winning score, can be selected — so
                    // the ~half that are farther skip isSafeToStandAt entirely and
                    // no BlockPos is allocated for a culled candidate.
                    int ex = px + dx - tx, ey = py + dy - ty, ez = pz + dz - tz;
                    double distToTarget = (double) ex * ex + (double) ey * ey + (double) ez * ez;
                    if (distToTarget >= playerDistToTarget) continue;

                    double distToPlayer = (double) dx * dx + (double) dy * dy + (double) dz * dz;
                    double score = distToTarget + distToPlayer * 0.5;
                    if (score >= bestScore) continue;

                    int wx = px + dx, wy = py + dy, wz = pz + dz;
                    if (!access.isSafeToStandAt(wx, wy, wz)) continue;

                    bestScore = score;
                    bestPos = new BlockPos(wx, wy, wz);
                    if (distToPlayer < 4 && distToTarget < playerDistToTarget * 0.5) return bestPos;
                }
            }
        }
        return bestPos;
    }

    /**
     * COLLIDER raycast core shared by the main-thread {@link #findVisibleAimPoint}
     * and the off-thread stand-spot search. Casts from {@code eye} to {@code point}
     * over {@code view} and accepts when the ray reaches {@code target} itself (or
     * flies clear). The caller supplies the block view (live world on the client
     * thread, immutable snapshot on the worker) and the shape context — the player
     * on-thread, {@link ShapeContext#absent()} off-thread; for the full-cube blocks
     * mined here the two yield identical collision, so no behaviour drifts between
     * the sync and async reachability tests.
     */
    private static boolean rayReachesTarget(BlockView view, Vec3d eye, Vec3d point, BlockPos target, ShapeContext ctx) {
        BlockHitResult hit = view.raycast(new RaycastContext(
            eye, point,
            RaycastContext.ShapeType.COLLIDER,
            RaycastContext.FluidHandling.NONE,
            ctx));
        return hit == null || hit.getType() != HitResult.Type.BLOCK || hit.getBlockPos().equals(target);
    }

    // =========================================================================
    // Walk-Target Exclusion
    // =========================================================================

    /**
     * Exclude a failed walk target plus every listed block stacked above it:
     * if the base of a column cannot be worked, the blocks above it cannot be
     * either (a ceiling chimney is unworkable as a whole).
     */
    private void excludeWalkColumn(BlockPos target) {
        walkExclusions.exclude(target.asLong());
        for (BlockPos pos : blocksToMine) {
            if (pos.getX() == target.getX() && pos.getZ() == target.getZ() && pos.getY() > target.getY()) {
                walkExclusions.exclude(pos.asLong());
            }
        }
        walkTargetTickValid = false;
    }

    /**
     * Exclude the whole scored cluster around a failed walk target — the same
     * 5x5x5 neighbourhood findWalkTarget scores on — not just the single block.
     * A single-block exclusion lets findWalkTarget immediately re-nominate an
     * adjacent block of the same cluster, so an unwalkable mass fixates the
     * miner; excluding the neighbourhood makes it actually move on.
     */
    private void excludeWalkCluster(BlockPos center) {
        walkExclusions.exclude(center.asLong());
        BlockPos.Mutable p = new BlockPos.Mutable();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dy = -2; dy <= 2; dy++) {
                for (int dz = -2; dz <= 2; dz++) {
                    p.set(center.getX() + dx, center.getY() + dy, center.getZ() + dz);
                    if (blocksToMineSet.contains(p)) walkExclusions.exclude(p.asLong());
                }
            }
        }
        walkTargetTickValid = false;
    }

    /**
     * Abandon the current walk target: exclude its cluster and immediately mine
     * any reachable block instead of bouncing back into walk-target selection
     * (which would re-pick another far cluster and never mine). Falls to IDLE
     * only when nothing is reachable, so normal traversal can resume.
     */
    private void giveUpWalk(BlockPos walkTarget) {
        excludeWalkCluster(walkTarget);
        releaseAllKeys();
        scanBlocks();
        scanTicks = 0;
        if (hasMineableCandidate()) {
            setState(MinerState.MINING);
            tickMining();
        } else {
            setState(MinerState.IDLE);
        }
    }

    /** findMiningPosition is expensive; cache its result per walk target. */
    private BlockPos miningSpotFor(BlockPos target) {
        if (target.equals(standSpotTarget) && standSpotCache != null
            && ru.smole.addon.pathfinder.MovementHelper.isSafeToStandAt(mc.world, standSpotCache)) {
            return standSpotCache;
        }
        standSpotTarget = target;
        standSpotCache = findMiningPosition(target);
        return standSpotCache;
    }

    // =========================================================================
    // Reachability
    // =========================================================================

    private boolean isBlockAccessible(BlockPos playerPos, BlockPos blockPos) {
        int heightDiff = blockPos.getY() - playerPos.getY();
        if (heightDiff <= 2) return true;

        double horizontalDistSq =
            (blockPos.getX() - playerPos.getX()) * (blockPos.getX() - playerPos.getX()) +
            (blockPos.getZ() - playerPos.getZ()) * (blockPos.getZ() - playerPos.getZ());

        return horizontalDistSq <= 4 && heightDiff <= 4;
    }

    // MightyMiner-style selection-cost weights (non-angular part; the sweep adds
    // the angular term with coefficient 1). priority == 1 (no per-block priority).
    private static final float MINING_COEF = 3.0f;
    private static final float DISTANCE_COEF = 0.3f;

    /**
     * Schedule an eased head-turn to {@code pos}: aim at a scattered point on
     * its visible face (nearest by angle), over a randomized, distance-scaled
     * duration with a random easing curve and Bezier bow; ~50% of the time add a
     * second "settle" hop to a farther point at double the duration. Faithful
     * port of MightyMiner's BreakingState.initializeRotation.
     */
    private void scheduleTransition(BlockPos pos) {
        if (mc.player == null || miningRot == null) return;
        Vec3d eyePos = mc.player.getEyePos();

        List<Vec3d> pts = scatteredAimPoints(pos, eyePos);
        Vec3d hop1;
        if (pts.isEmpty()) {
            Vec3d fallback = visibleAimPoint(pos);
            if (fallback == null) return;         // unreachable: leave the head put
            hop1 = fallback;
        } else {
            hop1 = pts.get(0);
        }

        float minP = minPitch.get().floatValue();
        float h1Yaw = getYaw(hop1);
        float h1Pitch = MathHelper.clamp(getPitch(hop1), minP, clampMaxPitch);

        // Small-turn snap-through: an adjacent-block or straight-down continuation
        // barely moves the crosshair, so the full humanized ease (below) would only
        // hold the break gate shut — getCrosshairBlock() must report the new block
        // before a swing lands — for ~2-3 ticks/block with no anti-cheat benefit.
        // In-game this stall was ~14 of 20 mining ticks (flat ~6 BPS vs a
        // straight-down bore's ~20). Land the tiny turn in a single ~1-tick
        // micro-hop (no scatter second hop, no bow) so mining resumes at break
        // speed; the full ease is kept for large repositioning turns. Gated by
        // small-turn-snap (0 disables, restoring the old behaviour). See
        // RotationSnapPolicy.
        float turnDeg = SweepAimController.angularDistance(serverYaw, serverPitch, h1Yaw, h1Pitch);
        if (RotationSnapPolicy.shouldSnap(turnDeg, smallTurnSnap.get().floatValue())) {
            if (diagnostics.get()) diagWinSnaps++;
            miningRot.clear();
            // Fixed-duration micro-hop, NOT floored by max-turn-speed — the small
            // flick to a neighbour must land in ~1 tick so the break gate opens.
            miningRot.queue(EaseRotation.buildSnap(h1Yaw, h1Pitch, SMALL_TURN_SNAP_MS));
            miningRot.start(serverYaw, serverPitch, nowMs());
            return;
        }

        long base = transitionTime.get() + (transitionTimeRandom.get() > 0
            ? rotRandom.nextInt(transitionTimeRandom.get() + 1) : 0);
        double cap = maxTurnSpeed.get();
        float curve = curveAmount.get().floatValue();

        // Every hop starts from rest (EASE_IN_OUT_SINE) so the head ramps up
        // instead of lurching at peak speed on frame one — see buildHop. The
        // randomized duration (transition-time-random) and signed Bezier bow
        // keep the motion human, not uniform.
        miningRot.clear();
        miningRot.queue(EaseRotation.buildHop(serverYaw, serverPitch, h1Yaw, h1Pitch,
            base, cap, (rotRandom.nextBoolean() ? 1f : -1f) * curve));

        // Settle hop: a second drift to a farther point on the same block.
        if (settleDrift.get() && pts.size() >= 2 && rotRandom.nextBoolean()) {
            int half = pts.size() / 2;                                          // >= 1
            Vec3d hop2 = pts.get(half + rotRandom.nextInt(pts.size() - half));  // farther half
            float h2Yaw = getYaw(hop2);
            float h2Pitch = MathHelper.clamp(getPitch(hop2), minP, clampMaxPitch);
            miningRot.queue(EaseRotation.buildHop(h1Yaw, h1Pitch, h2Yaw, h2Pitch,
                base * 2L, cap, (rotRandom.nextBoolean() ? 1f : -1f) * curve));
        }

        miningRot.start(serverYaw, serverPitch, nowMs());
    }

    /**
     * Scattered, eye-visible aim points on {@code pos}'s exposed faces, sorted
     * nearest-angle first from the current look. Reuses the same face-selection
     * and COLLIDER-raycast visibility test as {@link #findVisibleAimPoint}.
     */
    private List<Vec3d> scatteredAimPoints(BlockPos pos, Vec3d eyePos) {
        List<Vec3d> out = new ArrayList<>();
        if (mc.world == null || mc.player == null) return out;

        Vec3d blockCenter = Vec3d.ofCenter(pos);
        for (Direction dir : Direction.values()) {
            Vec3d normal = new Vec3d(dir.getOffsetX(), dir.getOffsetY(), dir.getOffsetZ());
            if (eyePos.subtract(blockCenter).dotProduct(normal) <= 0) continue; // face away
            if (!mc.world.getBlockState(pos.offset(dir)).isAir()) continue;      // occluded
            for (double[] off : FaceScatter.pointsOnFace(
                    dir.getOffsetX(), dir.getOffsetY(), dir.getOffsetZ(), 20, rotRandom)) {
                Vec3d point = new Vec3d(pos.getX() + off[0], pos.getY() + off[1], pos.getZ() + off[2]);
                if (!pitchWithinLimits(eyePos, point)) continue;
                BlockHitResult hit = mc.world.raycast(new RaycastContext(
                    eyePos, point,
                    RaycastContext.ShapeType.COLLIDER,
                    RaycastContext.FluidHandling.NONE,
                    mc.player));
                if (hit == null || hit.getType() != HitResult.Type.BLOCK
                    || hit.getBlockPos().equals(pos)) {
                    out.add(point);
                }
            }
        }
        out.sort(Comparator.comparingDouble(p ->
            SweepAimController.angularDistance(serverYaw, serverPitch, getYaw(p), getPitch(p))));
        return out;
    }

    /**
     * Player-eye aim point for a block, memoized for the current tick. The
     * world and the eye position are constant within a tick, so the (up to
     * 5-raycast) findVisibleAimPoint result is identical no matter which helper
     * asks first — this collapses the 2-4 duplicate reachability passes per
     * tick (findBestReachableBlock, hasLocalMass, collectAimCandidates,
     * findNextTarget) down to one raycast per block.
     */
    private Vec3d visibleAimPoint(BlockPos pos) {
        if (mc.player == null || mc.world == null) return null;
        long key = pos.asLong();
        Vec3d cached = aimPointMemo.get(key);
        if (cached != null) return cached == AIM_MISS ? null : cached;
        Vec3d result = findVisibleAimPoint(mc.player.getEyePos(), pos);
        aimPointMemo.put(key, result == null ? AIM_MISS : result);
        return result;
    }

    /** Player-eye reachability, memoized for the current tick. */
    private boolean reachableFromEye(BlockPos pos) {
        return visibleAimPoint(pos) != null;
    }

    /**
     * Eye-independent per-block facts, memoized for the current tick: block
     * state, hardness, tool break delta/ticks and accessibility. The four
     * MINING target-selection passes (collectAimCandidates,
     * findBestReachableBlock, hasLocalMass, findNextTarget) each recomputed
     * these separately; the world is constant within a tick, so each block's
     * facts are computed once here and shared. Deliberately does not include
     * the aim point / eye reachability (see {@link #visibleAimPoint}) — those
     * stay on their own memo since they are consulted by callers that must
     * not be gated on breakDelta > 0 (e.g. the mine-vs-walk decision).
     */
    private BlockEval evalAt(BlockPos playerPos, BlockPos pos) {
        long key = pos.asLong();
        BlockEval e = evalMemo.get(key);
        if (e != null) return e;
        BlockState state = mc.world.getBlockState(pos);
        float hardness = state.getHardness(mc.world, pos);
        float breakDelta = state.isAir() ? 0f : state.calcBlockBreakingDelta(mc.player, mc.world, pos);
        int breakTicks = breakDelta > 0f ? BreakTiming.classify(breakDelta, mc.player.isOnGround()).breakTicks() : 0;
        boolean accessible = isBlockAccessible(playerPos, pos);
        e = new BlockEval(state, hardness, breakDelta, breakTicks, accessible);
        evalMemo.put(key, e);
        return e;
    }

    private boolean isBlockReachable(Vec3d eyePos, Vec3d blockCenter) {
        BlockPos pos = new BlockPos(
            (int) Math.floor(blockCenter.x),
            (int) Math.floor(blockCenter.y),
            (int) Math.floor(blockCenter.z)
        );
        return findVisibleAimPoint(eyePos, pos) != null;
    }

    /**
     * The point on the block the crosshair can actually land on, or null if
     * there is none. Tries the near-face heuristic point, the block center,
     * then every exposed face turned toward the eyes; a point qualifies only
     * when the ray from the eyes reaches this block itself (or flies clear).
     * A ray that stops in a different block would mine that block instead, so
     * "reachable through a mineable neighbour" ghosts — targets one block
     * behind a wall — are rejected outright instead of stalling the sweep.
     */
    private Vec3d findVisibleAimPoint(Vec3d eyePos, BlockPos pos) {
        if (mc.world == null || mc.player == null) return null;

        Vec3d blockCenter = Vec3d.ofCenter(pos);
        double dx = blockCenter.x - eyePos.x;
        double dy = blockCenter.y - eyePos.y;
        double dz = blockCenter.z - eyePos.z;
        double horizontalDist = Math.sqrt(dx * dx + dz * dz);

        if (dy > 0.5 && horizontalDist < 0.3) return null;
        if (dy < -4.0 && horizontalDist < 0.3) return null;

        // Aim points sit 0.05 inside the face so the raycast unambiguously
        // enters the block instead of grazing a shared face plane.
        List<Vec3d> points = new ArrayList<>(6);

        // Non-full-cube targets — passable plants (flowers, short grass,
        // saplings, crops, sugarcane) and slabs/stairs — have an outline
        // smaller than the 1x1x1 cell. The unit-cube face-offset points below
        // can land OUTSIDE that outline (e.g. the top-face point at y+0.95 sits
        // ABOVE a poppy's 0.625 outline), so getCrosshairBlock()'s OUTLINE
        // raycast sails past the block and the break gate never opens — short
        // plants only broke once the player backed off past ~1.5 blocks and the
        // block-centre point took over. Aim at the outline's own bounding-box
        // centre first: it is inside the (single-box) outline by construction
        // and is exactly what the crosshair must hit to break the block. Gated
        // on non-full-cube so solid mining and dig-straight-down are untouched.
        VoxelShape outline = mc.world.getBlockState(pos).getOutlineShape(mc.world, pos);
        if (!outline.isEmpty() && (
                outline.getMin(Direction.Axis.X) > 0.0 || outline.getMax(Direction.Axis.X) < 1.0 ||
                outline.getMin(Direction.Axis.Y) > 0.0 || outline.getMax(Direction.Axis.Y) < 1.0 ||
                outline.getMin(Direction.Axis.Z) > 0.0 || outline.getMax(Direction.Axis.Z) < 1.0)) {
            points.add(new Vec3d(
                pos.getX() + (outline.getMin(Direction.Axis.X) + outline.getMax(Direction.Axis.X)) / 2.0,
                pos.getY() + (outline.getMin(Direction.Axis.Y) + outline.getMax(Direction.Axis.Y)) / 2.0,
                pos.getZ() + (outline.getMin(Direction.Axis.Z) + outline.getMax(Direction.Axis.Z)) / 2.0));
        }

        if (dy > 0 && horizontalDist < 1.5) {
            points.add(blockCenter.add(0, -0.45, 0));
        } else if (dy < -1 && horizontalDist < 1.5) {
            points.add(blockCenter.add(0, 0.45, 0));
        }
        points.add(blockCenter);
        for (Direction d : Direction.values()) {
            Vec3d normal = new Vec3d(d.getOffsetX(), d.getOffsetY(), d.getOffsetZ());
            if (eyePos.subtract(blockCenter).dotProduct(normal) <= 0) continue;
            if (!mc.world.getBlockState(pos.offset(d)).isAir()) continue;
            Vec3d point = blockCenter.add(normal.multiply(0.45));
            if (!points.contains(point)) points.add(point);
        }

        for (Vec3d point : points) {
            if (!pitchWithinLimits(eyePos, point)) continue;
            // The COLLIDER raycast plus the hit==pos acceptance test (shared with
            // the off-thread stand-spot search via rayReachesTarget) already
            // rejects any occluder between the eye and the target, breakable or
            // not, exactly — no separate unbreakable pre-scan.
            if (rayReachesTarget(mc.world, eyePos, point, pos, ShapeContext.of(mc.player))) {
                return point;
            }
        }
        return null;
    }

    private boolean pitchWithinLimits(Vec3d eyePos, Vec3d point) {
        double dx = point.x - eyePos.x;
        double dy = point.y - eyePos.y;
        double dz = point.z - eyePos.z;
        double horizDist = Math.sqrt(dx * dx + dz * dz);
        float requiredPitch = (float) -Math.toDegrees(Math.atan2(dy, horizDist));
        // Digging straight down in your own column is a normal mining move
        // (layer mining depends on it), but it needs pitch ~88-90 which any
        // sane max-pitch cuts off — exempt it instead of wedging on the block
        // underfoot forever.
        boolean ownColumnDig = requiredPitch > 0 && horizDist < 0.8;
        return (requiredPitch <= maxPitch.get().floatValue() || ownColumnDig)
            && requiredPitch >= minPitch.get().floatValue();
    }

    private BlockPos getCrosshairBlock() {
        if (mc.player == null || mc.world == null) return null;

        Vec3d eyePos = mc.player.getEyePos();
        // The LIVE head, not the clean driver angle. This method answers "which
        // block will the next click actually hit", and vanilla answers that from
        // mc.crosshairTarget — a ray cast from the applied rotation. serverYaw and
        // serverPitch are deliberately kept free of the wobble, the jitter and the
        // slew's transient lag (see applyRotationFrame), so a ray built from them
        // is up to ~3.6 degrees off what the player is really looking at, which is
        // about a quarter of a block at reach. Every consumer here is a gate on
        // vanilla's behaviour — the whitelist release, crosshairOnTarget, the break
        // watch — so they have to be asking about vanilla's ray, not ours.
        Vec3d lookVec = getVectorForRotation(mc.player.getPitch(), mc.player.getYaw());
        Vec3d endPos = eyePos.add(lookVec.multiply(range.get()));

        // OUTLINE, not COLLIDER: this is the break gate — "which block will the
        // next click actually hit". Vanilla breaks mc.crosshairTarget, an OUTLINE
        // raycast. Passable blocks (sugarcane, grass, flowers, crops, saplings)
        // have an EMPTY collision shape, so a COLLIDER ray flies straight through
        // them and returns the block behind (or null) — the gate then never sees
        // the passable target and the attack key is never held on it, so
        // foot-level plants never break while dig-straight-down (solid, full
        // collision cube) works. OUTLINE == COLLIDER for full cubes, so normal
        // mining and dig-down are unchanged.
        BlockHitResult hitResult = mc.world.raycast(new RaycastContext(
            eyePos, endPos,
            RaycastContext.ShapeType.OUTLINE,
            RaycastContext.FluidHandling.NONE,
            mc.player
        ));

        return hitResult.getType() == HitResult.Type.BLOCK ? hitResult.getBlockPos() : null;
    }

    // =========================================================================
    // Math Helpers
    // =========================================================================

    private float getYaw(Vec3d pos) {
        if (mc.player == null) return 0f;
        double diffX = pos.x - mc.player.getX();
        double diffZ = pos.z - mc.player.getZ();
        return (float) Math.toDegrees(Math.atan2(diffZ, diffX)) - 90f;
    }

    private float getPitch(Vec3d pos) {
        if (mc.player == null) return 0f;
        double diffX = pos.x - mc.player.getX();
        double diffY = pos.y - mc.player.getEyeY();
        double diffZ = pos.z - mc.player.getZ();
        double diffXZ = Math.sqrt(diffX * diffX + diffZ * diffZ);
        return (float) -Math.toDegrees(Math.atan2(diffY, diffXZ));
    }

    private Vec3d getVectorForRotation(float pitch, float yaw) {
        float yawRad = (float) Math.toRadians(yaw);
        float pitchRad = (float) Math.toRadians(pitch);
        float cosYaw = MathHelper.cos(-yawRad - (float) Math.PI);
        float sinYaw = MathHelper.sin(-yawRad - (float) Math.PI);
        float cosPitch = -MathHelper.cos(-pitchRad);
        float sinPitch = MathHelper.sin(-pitchRad);
        return new Vec3d(sinYaw * cosPitch, sinPitch, cosYaw * cosPitch);
    }

    private boolean isHoldingPickaxe() {
        if (mc.player == null) return false;
        String itemName = mc.player.getMainHandStack().getItem().getName().getString().toLowerCase();
        return itemName.contains("pickaxe");
    }

    private boolean isPlayerMoving() {
        if (mc.options == null) return false;
        return mc.options.forwardKey.isPressed() || mc.options.backKey.isPressed()
            || mc.options.leftKey.isPressed() || mc.options.rightKey.isPressed();
    }

    /** Let go of everything the server can see: keys, the path executor's keys, and
     *  — because {@code driveRotation} is left false by the caller — the camera.
     *  Every gate that means "the module must not be visible on the wire right now"
     *  goes through here. */
    private void standDown() {
        releaseAllKeys();
        if (pathExecutor != null) pathExecutor.releaseAllKeys();
        // A committed hop is only ever ticked from tickWalking, and every caller of
        // this method returns before reaching it — so the deadline stops counting
        // down while we are stood down. Left armed, the hop would resume with its
        // full 2 s budget after an unbounded pause (the failsafe hold alone is 30 s
        // by default) and drive forward+jump at a bearing from another era. Clearing
        // it here, on the short retry cooldown, means control coming back simply
        // re-evaluates the fork against the world as it is now. Guarded on an armed
        // hop so that with the ascent off (area mode, allow-jump off, chance 0) this
        // method is byte-for-byte what it was — it would otherwise stamp a cooldown
        // nothing reads except the diag line.
        if (ascentTarget != null) endAscent(ASCENT_RETRY_MS);
    }

    /** Resolve the failsafe settings for this tick. */
    private SuperMinerFailsafe.Config failsafeConfig() {
        return new SuperMinerFailsafe.Config(
            failsafe.get(),
            failsafeReaction.get(),
            failsafeRotationCheck.get(),
            failsafeTeleportCheck.get(),
            failsafeProximityCheck.get(),
            failsafeWorldChangeCheck.get(),
            respectServerRotation.get(),
            failsafeRotationThreshold.get().floatValue(),
            failsafeRotationEchoWindow.get().longValue(),
            failsafeTeleportDistance.get(),
            failsafeProximityRadius.get(),
            failsafeProximityHold.get(),
            failsafeConfirmMs.get(),
            failsafeReactDelay.get(),
            failsafeReactDelayRandom.get(),
            failsafePauseSeconds.get() * 1000L
        );
    }

    /** The source the notifier was built against, so a bot restart rebuilds it rather
     *  than keeping a capture machine nobody ticks any more. */
    private ScreenshotSource notifierSource;

    /**
     * Built on first use and rebuilt whenever the bot hands over a new screenshot
     * source. Everything network-facing now belongs to {@link SmoleBot}: it is the
     * module that stays enabled, so it is the only one that can own a socket and a
     * capture loop that must survive this module being toggled off.
     */
    private AlertNotifier notifier(SmoleBot bot) {
        ScreenshotSource source = bot.screenshots();
        if (notifier == null || notifierSource != source) {
            notifierSource = source;
            // Resolved here, with the source, rather than inside the send lambda: that
            // lambda runs on a worker thread, and the bot can be switched off between the
            // enqueue and the send, at which point bot.transport() is null and the message
            // dies as an uncaught NPE nobody sees.
            AlertNotifier.Transport transport = bot.transport();
            notifier = new AlertNotifier(
                new AlertDispatcher(),
                source,
                // Off the game thread: an HTTP round trip on the client thread would
                // stall the tick, and a stalled tick is its own tell.
                (url, contentType, body, nowMs) -> MeteorExecutor.execute(
                    () -> transport.post(url, contentType, body, nowMs)),
                new AlertNotifier.Context() {
                    @Override
                    public List<String> chatContext(int lines) {
                        return chatWatch.lastLines(lines);
                    }

                    @Override
                    public String footer() {
                        String server = mc.getCurrentServerEntry() != null
                            ? mc.getCurrentServerEntry().address : "singleplayer";
                        String who = mc.player != null ? mc.player.getGameProfile().name() : "?";
                        return server + " — " + who;
                    }

                    @Override
                    public String isoTimestamp(long nowMs) {
                        // Deliberately ignores nowMs. SuperMiner.nowMs() is
                        // System.nanoTime()/1e6 — monotonic, with an origin that is
                        // arbitrary and NOT the epoch — so Instant.ofEpochMilli(nowMs)
                        // stamps every embed with a 1970 date. Everything else on that
                        // clock (rate-limit windows, the 429 backoff) only ever takes
                        // differences, which is exactly why they are correct and this
                        // is not. This is the one place that needs an absolute
                        // wall-clock; do not "consistency-fix" it back to nowMs.
                        // Sub-second drift to the actual send time does not matter.
                        return Instant.now().toString();
                    }
                },
                MeteorExecutor::execute,
                () -> "smole" + Long.toHexString(ThreadLocalRandom.current().nextLong()));
        }
        return notifier;
    }

    /** The bot, if it is switched on and able to deliver. */
    private SmoleBot deliveringBot() {
        SmoleBot bot = Modules.get().get(SmoleBot.class);
        if (bot == null || !bot.isActive()) return null;
        if (bot.screenshots() == null || bot.transport() == null) return null;
        return bot;
    }

    /** Publish a fact. Everything about whether and how it is delivered is decided
     *  inside the notify package. */
    private void notify(NotifyEvent event) {
        SmoleBot bot = deliveringBot();
        if (bot == null) return;
        notifier(bot).post(event, notifySettings.config(bot.channelEndpoint()),
            bot.imageQuality(), nowMs());
    }

    /** The status rows, on this module's own monotonic clock. Public because the bot
     *  builds the same embed for a {@code /status} typed by hand. */
    public List<NotifyEvent.Field> statusFields() {
        return sessionFields(nowMs());
    }

    private List<NotifyEvent.Field> sessionFields(long nowMs) {
        long uptime = sessionStats.uptimeMs(nowMs);
        return List.of(
            new NotifyEvent.Field("Uptime",
                String.format(java.util.Locale.ROOT, "%d min", uptime / 60_000L), true),
            new NotifyEvent.Field("Blocks", Integer.toString(sessionStats.blocksBroken()), true),
            new NotifyEvent.Field("BPS",
                String.format(java.util.Locale.ROOT, "%.1f", sessionStats.bps(nowMs)), true),
            new NotifyEvent.Field("Position",
                String.format(java.util.Locale.ROOT, "%.0f %.0f %.0f",
                    sessionStats.lastX(), sessionStats.lastY(), sessionStats.lastZ()), true));
    }

    /** The notify sources that are polled rather than pushed. */
    private void pollNotifySources(long nowMs) {
        if (deliveringBot() == null) return;

        switch (healthWatch.poll(mc.player.getHealth(),
                notifySettings.lowHealth(), LOW_HEALTH_HYSTERESIS)) {
            case DEATH -> notify(NotifyEvent.of(NotifyKind.DEATH, "You died",
                String.format(java.util.Locale.ROOT, "at %.0f %.0f %.0f",
                    sessionStats.lastX(), sessionStats.lastY(), sessionStats.lastZ())));
            case LOW_HEALTH -> notify(NotifyEvent.of(NotifyKind.LOW_HEALTH, "Low health",
                String.format(java.util.Locale.ROOT, "%.1f HP left", mc.player.getHealth())));
            case NONE -> { }
        }

        // "Not mining" is only news when we were supposed to be mining. While the
        // failsafe layer holds control we are standing down on purpose — a long pause
        // easily outlasts the stuck threshold — and reporting that as stuck is a false
        // alarm about the module doing exactly what it was told. Same notion of
        // "holding" the tick loop uses to decide whether to stand down.
        boolean standingDown = failsafeLayer != null && failsafeLayer.holdsControl(nowMs);

        if (notifySettings.stuckEnabled() && !standingDown
            && sessionStats.stuckNow(nowMs, notifySettings.stuckMinutes() * 60_000L)) {
            notify(NotifyEvent.of(NotifyKind.STUCK, "Not mining",
                    "No block has broken in " + notifySettings.stuckMinutes() + " min.")
                .withFields(sessionFields(nowMs)));
        }

        if (notifySettings.statusEnabled()
            && nowMs - lastStatusMs >= notifySettings.statusIntervalMinutes() * 60_000L) {
            lastStatusMs = nowMs;
            notify(NotifyEvent.of(NotifyKind.STATUS, "SuperMiner status",
                    String.format(java.util.Locale.ROOT, "%.1f HP · %.0f food",
                        mc.player.getHealth(),
                        (float) mc.player.getHungerManager().getFoodLevel()))
                .withFields(sessionFields(nowMs)));
        }
    }

    /** Netty thread. The layer only translates and queues here — reading the world
     *  or the player off the client thread is a data race. */
    @EventHandler
    private void onPacketReceive(PacketEvent.Receive event) {
        SuperMinerFailsafe f = failsafeLayer;
        if (f != null) f.onPacket(event.packet);
    }

    /** A world arrived while we were mining in another one: a warp, a dimension
     *  change, a server move. */
    @EventHandler
    private void onGameJoined(GameJoinedEvent event) {
        if (failsafeLayer != null) failsafeLayer.onWorldChange(failsafeConfig(), nowMs());
    }

    /** Client thread. Every line is remembered; only some are worth reporting. */
    @EventHandler
    private void onReceiveMessage(ReceiveMessageEvent event) {
        String line = event.getMessage().getString();
        chatWatch.record(line);

        if (!notifySettings.chatEnabled() || deliveringBot() == null) return;
        if (mc.player == null) return;

        String self = mc.player.getGameProfile().name();
        if (ChatWatch.isAboutMe(line, self, notifySettings.chatKeywords())) {
            notify(NotifyEvent.of(NotifyKind.CHAT_MENTION, "Mentioned in chat", line));
        }
    }

    /** Main client thread, not netty: {@code ClientConnection} only stores the
     *  disconnect reason and closes the channel when {@code channelInactive} fires
     *  on netty, but {@code handleDisconnection()} — which actually invokes
     *  {@code onDisconnected} and triggers this event — runs from
     *  {@code ClientConnection.tick()}, driven by {@code MinecraftClient.tick()}.
     *  Still must not block here: the actual HTTP send is handed to
     *  {@link MeteorExecutor} inside {@link #notifier(SmoleBot)} precisely so this path
     *  never stalls the client, and {@link AlertNotifier#post} is synchronised
     *  and safe to call from any thread regardless. No screenshot: by the time
     *  this fires the world is gone, and the reason string already carries what
     *  the operator needs — requesting a frame here would only risk a capture
     *  that can never complete. */
    @EventHandler
    private void onDisconnect(DisconnectEvent event) {
        notify(NotifyEvent.of(NotifyKind.DISCONNECT, "Disconnected",
                event.getReason() == null || event.getReason().isBlank()
                    ? "No reason given." : event.getReason())
            .withoutScreenshot()
            .withFields(sessionFields(nowMs())));
    }

    /** The world went away. Nothing to capture any more, so release the camera state
     *  the same way a deactivate would. */
    @EventHandler
    private void onGameLeft(GameLeftEvent event) {
        chatWatch.clear();
    }

    private void releaseAllKeys() {
        if (mc.options == null) return;
        mc.options.jumpKey.setPressed(false);
        mc.options.sneakKey.setPressed(false);
        mc.options.forwardKey.setPressed(false);
        mc.options.backKey.setPressed(false);
        mc.options.leftKey.setPressed(false);
        mc.options.rightKey.setPressed(false);
        mc.options.sprintKey.setPressed(false);
        mc.options.attackKey.setPressed(false);
    }

    // =========================================================================
    // Render
    // =========================================================================

    @EventHandler
    private void onRender(Render3DEvent event) {
        applyRotationFrame();

        if (!render.get()) return;

        // Current target
        if (renderCurrentTarget.get() && targetBlock != null) {
            event.renderer.box(targetBlock, currentTargetSideColor.get(), currentTargetLineColor.get(), shapeMode.get(), 0);
        }

        // Next target
        if (renderNextTarget.get() && nextTarget != null && !nextTarget.equals(targetBlock)) {
            event.renderer.box(nextTarget, nextTargetSideColor.get(), nextTargetLineColor.get(), shapeMode.get(), 0);
            if (targetBlock != null) {
                event.renderer.line(
                    targetBlock.getX() + 0.5, targetBlock.getY() + 0.5, targetBlock.getZ() + 0.5,
                    nextTarget.getX() + 0.5, nextTarget.getY() + 0.5, nextTarget.getZ() + 0.5,
                    nextTargetLineColor.get()
                );
            }
        }

        // All blocks to mine
        if (renderBlocksToMine.get()) {
            SettingColor fadedSide = new SettingColor(sideColor.get().r, sideColor.get().g, sideColor.get().b, 40);
            SettingColor fadedLine = new SettingColor(lineColor.get().r, lineColor.get().g, lineColor.get().b, 150);
            for (BlockPos pos : blocksToMine) {
                if (pos.equals(targetBlock) || pos.equals(nextTarget)) continue;
                event.renderer.box(pos, fadedSide, fadedLine, shapeMode.get(), 0);
            }
        }

        // Mining area
        if (useArea.get() && renderArea.get()) {
            int minX = Math.min(pos1.get().getX(), pos2.get().getX());
            int minY = Math.min(pos1.get().getY(), pos2.get().getY());
            int minZ = Math.min(pos1.get().getZ(), pos2.get().getZ());
            int maxX = Math.max(pos1.get().getX(), pos2.get().getX()) + 1;
            int maxY = Math.max(pos1.get().getY(), pos2.get().getY()) + 1;
            int maxZ = Math.max(pos1.get().getZ(), pos2.get().getZ()) + 1;

            event.renderer.box(minX, minY, minZ, maxX, maxY, maxZ,
                areaSideColor.get(), areaLineColor.get(), shapeMode.get(), 0);

            if (layerMining.get()) {
                int[] layerBounds = getCurrentLayerBounds();
                if (layerBounds != null) {
                    SettingColor layerSide = new SettingColor(0, 255, 0, 30);
                    SettingColor layerLine = new SettingColor(0, 255, 0, 150);
                    event.renderer.box(minX, layerBounds[0], minZ, maxX, layerBounds[1] + 1, maxZ,
                        layerSide, layerLine, ShapeMode.Both, 0);
                }
            }
        }

        // Pathfinder path
        if (usePathfinder.get() && renderPath.get() && pathExecutor != null && pathExecutor.isActive()) {
            List<BlockPos> pathToRender = pathExecutor.getRemainingPath();
            if (pathToRender != null && !pathToRender.isEmpty()) {
                SettingColor pathSide = new SettingColor(pathColor.get().r, pathColor.get().g, pathColor.get().b, 30);
                for (int i = 0; i < pathToRender.size(); i++) {
                    BlockPos pos = pathToRender.get(i);
                    double renderY = pos.getY();

                    event.renderer.box(
                        pos.getX() + 0.25, renderY, pos.getZ() + 0.25,
                        pos.getX() + 0.75, renderY + 0.05, pos.getZ() + 0.75,
                        pathSide, pathColor.get(), ShapeMode.Both, 0
                    );

                    if (i < pathToRender.size() - 1) {
                        BlockPos next = pathToRender.get(i + 1);
                        event.renderer.line(
                            pos.getX() + 0.5, renderY + 0.05, pos.getZ() + 0.5,
                            next.getX() + 0.5, next.getY() + 0.05, next.getZ() + 0.5,
                            pathColor.get()
                        );
                    }
                }
            }
        }
    }
}
