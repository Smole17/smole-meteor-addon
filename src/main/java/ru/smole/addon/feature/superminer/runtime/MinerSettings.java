package ru.smole.addon.feature.superminer.runtime;

import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.utils.misc.Keybind;
import net.minecraft.block.Block;
import net.minecraft.util.math.BlockPos;
import ru.smole.addon.feature.superminer.ListMode;
import ru.smole.addon.feature.superminer.MineMode;
import ru.smole.addon.feature.superminer.VerticalBoundsPolicy;
import ru.smole.addon.feature.superminer.failsafe.FailsafeReaction;
import ru.smole.addon.feature.superminer.notify.ChatKeywords;
import ru.smole.addon.feature.superminer.notify.NotifySettings;

import java.util.List;

/**
 * Every user-facing knob SuperMiner has, and nothing else.
 *
 * <p><b>The declarations here are load-bearing, not decorative.</b> Meteor
 * persists a setting by its group name and its own name, so a saved config is
 * keyed on exactly the strings below. Renaming a group, renaming a setting, or
 * moving one between groups silently drops that value back to its default on
 * every existing installation. The declaration ORDER is what the GUI renders,
 * so it is preserved too — including the fact that {@link #notify} is built
 * last, after the render group.
 *
 * <p>Thirty-seven further knobs used to live here and are now fixed constants
 * on their owning collaborators. Each was internal tuning — a humanisation
 * amplitude, a failsafe threshold, a pathfinder bound, a render colour —
 * derived to fix a specific reported problem rather than to express a
 * preference. What is left is what a user genuinely has to decide per server or
 * per mine.
 */
public final class MinerSettings {

    // Group creation order is GUI order. Do not reorder.
    private final SettingGroup sgGeneral;
    private final SettingGroup sgHumanize;
    private final SettingGroup sgArea;
    private final SettingGroup sgRotation;
    private final SettingGroup sgPathfinder;
    private final SettingGroup sgFilter;
    private final SettingGroup sgFailsafe;
    private final SettingGroup sgNotify;
    private final SettingGroup sgRender;
    private final SettingGroup sgSession;

    // --- General ---

    public final Setting<MineMode> mineMode;
    public final Setting<Double> sweepSpeed;
    public final Setting<Double> sweepArc;
    public final Setting<Boolean> diagnostics;
    public final Setting<Boolean> debugObserveManual;
    public final Setting<Boolean> humanize;
    public final Setting<Double> range;
    public final Setting<Boolean> onlyPickaxe;
    public final Setting<Boolean> holdReset;
    public final Setting<Double> holdResetInterval;

    // --- Mining Area ---

    public final Setting<Boolean> useArea;
    public final Setting<BlockPos> pos1;
    public final Setting<BlockPos> pos2;
    public final Setting<Boolean> layerMining;
    public final Setting<Integer> layerHeight;
    public final Setting<Boolean> topToBottom;
    public final Setting<Integer> layerClearPercent;

    // --- Rotation ---

    public final Setting<Boolean> rotate;
    public final Setting<Double> rotationSpeed;
    public final Setting<Double> maxTurnSpeed;
    public final Setting<Double> minPitch;
    public final Setting<Double> maxPitch;

    // --- Pathfinder ---

    public final Setting<Boolean> usePathfinder;
    public final Setting<Boolean> autoWalk;
    public final Setting<Boolean> allowSprint;
    public final Setting<Integer> sprintJumpDistance;
    public final Setting<Boolean> allowJump;
    public final Setting<Integer> maxDescentDepth;
    public final Setting<Integer> layerDwellTicks;
    public final Setting<Boolean> useSneak;
    public final Setting<Boolean> returnToArea;
    public final Setting<Boolean> pauseMiningWhileMoving;
    public final Setting<Boolean> creepIntoWall;
    public final Setting<Boolean> renderPath;

    // --- Block Filter ---

    public final Setting<ListMode> listMode;
    public final Setting<List<Block>> blacklist;
    public final Setting<List<Block>> whitelist;
    public final Setting<Keybind> selectBlockBind;

    // --- Failsafe ---

    public final Setting<Boolean> respectServerRotation;
    public final Setting<Boolean> failsafe;
    public final Setting<FailsafeReaction> failsafeReaction;
    public final Setting<Boolean> failsafeRotationCheck;
    public final Setting<Boolean> failsafeTeleportCheck;
    public final Setting<Boolean> failsafeProximityCheck;
    public final Setting<Boolean> failsafeWorldChangeCheck;
    public final Setting<Boolean> failsafeDesktopAlert;
    public final Setting<Boolean> failsafeServerScreenCheck;
    public final Setting<Boolean> failsafeChatCheck;
    public final Setting<List<String>> failsafeChatKeywordList;

    /** Compiled from {@link #failsafeChatKeywordList}, recompiled only when the
     *  operator edits it. Deliberately NOT the notify list: an over-broad entry
     *  there merely swallows alerts, whereas the same entry here would pause the
     *  module on every chat line. */
    private ChatKeywords compiledFailsafeKeywords = ChatKeywords.NONE;

    // --- Render ---

    public final Setting<Boolean> render;
    public final Setting<Boolean> renderBlocksToMine;
    public final Setting<Boolean> renderCurrentTarget;
    public final Setting<Boolean> renderNextTarget;
    public final Setting<Boolean> renderArea;
    public final Setting<ShapeMode> shapeMode;

    // --- Session ---

    public final Setting<Double> sessionLimitHours;
    public final Setting<List<String>> sessionEndCommands;

    // --- Notifications ---

    public final NotifySettings notify;

    public MinerSettings(Settings settings) {
        sgGeneral = settings.getDefaultGroup();
        sgHumanize = settings.createGroup("Humanize");
        sgArea = settings.createGroup("Mining Area");
        sgRotation = settings.createGroup("Rotation");
        sgPathfinder = settings.createGroup("Pathfinder");
        sgFilter = settings.createGroup("Block Filter");
        sgFailsafe = settings.createGroup("Failsafe");
        sgNotify = settings.createGroup("Notifications");
        sgRender = settings.createGroup("Render");
        sgSession = settings.createGroup("Session");

        // --- General ---

        mineMode = sgGeneral.add(new EnumSetting.Builder<MineMode>()
            .name("mine-mode")
            .description("Adaptive = tap instant blocks, hold slow ones (human-like). Hold/Click = manual override. Sweep = max throughput: the head glides across the mass at a constant speed with LMB held, breaking blocks as the crosshair crosses them (like a human sweeping) instead of aiming at each block one at a time — much faster in dense areas, but the least human-like.")
            .defaultValue(MineMode.Adaptive)
            .build()
        );

        sweepSpeed = sgRotation.add(new DoubleSetting.Builder()
            .name("sweep-speed")
            .description("Sweep mode only: constant head speed (degrees/second) gliding across the mass. Vanilla breaks at most one block PER TICK (20/s), so the goal is to advance ~one block per tick: too low re-mines the same block, too high skips blocks between ticks. Measured manual mining sweeps at ~450-550 deg/s for ~20 BPS. Tune up until BPS peaks, then back off. Not limited by max-turn-speed.")
            .defaultValue(500.0)
            .min(60).max(1200).sliderRange(120, 900)
            .visible(() -> mineMode.get() == MineMode.Sweep)
            .build()
        );

        sweepArc = sgRotation.add(new DoubleSetting.Builder()
            .name("sweep-arc")
            .description("Sweep mode: HALF-width (degrees) of the working sector the head is allowed to sweep, measured from the frozen forward heading it faces when the pass starts. This is the anti-spin bound: at 80 the head reaches the blocks beside the body once the creep has buried it in the mass, so it whips ~160 degrees from wall to wall at sweep-speed — reads as spinning. 45 keeps the pass on the face in front; blocks that end up outside are still mined, by a single calm turn once the face is clear. Lower = calmer and more human, higher = fewer repositions.")
            .defaultValue(45.0)
            .min(15).max(80).sliderRange(20, 80)
            .visible(() -> mineMode.get() == MineMode.Sweep)
            .build()
        );

        // passage-first and front-first used to be toggles here. Both defaulted to on,
        // both existed only because a reported bug needed them, and neither is a matter
        // of taste — so they are unconditional sweep behaviour now rather than settings
        // (the mining order lives in tickSweepMining's weigher and its FRONT-DRILL
        // branch). Passage-first = clear the walkable 1x2 slot across the face before the
        // blocks above head, so a corridor opens first. Front-first = break the near low
        // block dead ahead before reaching past it ("mined the far blocks, left the one
        // right in front"). Neither narrows the sweep, so flat throughput is unchanged.

        diagnostics = sgGeneral.add(new BoolSetting.Builder()
            .name("diagnostics")
            .description("Log a per-second mining throughput/stall breakdown to chat (down vs flat BPS, eases/block, crosshair-arrival stalls, state flips, walk-past-reachable). For tuning; leave off normally.")
            .defaultValue(false)
            .build()
        );

        debugObserveManual = sgGeneral.add(new BoolSetting.Builder()
            .name("debug-observe-manual")
            .description("Debug: SuperMiner takes NO control — it only WATCHES you mine by hand and logs your blocks/sec, attack-key hold %, head turn speed and walk % each second, so your manual technique can be captured and replicated. Enable this, then mine manually; disable to mine normally.")
            .defaultValue(false)
            .build()
        );

        humanize = sgHumanize.add(new BoolSetting.Builder()
            .name("humanize")
            .description("Add human input cadence (reaction delay, inter-block pauses). Adaptive mode only.")
            .defaultValue(true)
            .visible(() -> mineMode.get() == MineMode.Adaptive)
            .build()
        );

        range = sgGeneral.add(new DoubleSetting.Builder()
            .name("range")
            .description("Maximum range to mine blocks.")
            .defaultValue(4.5)
            .min(1).max(6).sliderRange(1, 6)
            .build()
        );

        onlyPickaxe = sgGeneral.add(new BoolSetting.Builder()
            .name("only-pickaxe")
            .description("Only mine when holding a pickaxe.")
            .defaultValue(true)
            .build()
        );

        holdReset = sgGeneral.add(new BoolSetting.Builder()
            .name("hold-reset")
            .description("Periodically release and re-press attack key to prevent stuck mining.")
            .defaultValue(false)
            .visible(() -> mineMode.get() == MineMode.Hold)
            .build()
        );

        holdResetInterval = sgGeneral.add(new DoubleSetting.Builder()
            .name("hold-reset-interval")
            .description("Interval in seconds between hold resets.")
            .defaultValue(2.0)
            .min(0.5).max(10.0).sliderRange(0.5, 10.0)
            .visible(() -> mineMode.get() == MineMode.Hold && holdReset.get())
            .build()
        );

        // --- Mining Area ---

        useArea = sgArea.add(new BoolSetting.Builder()
                .name("use-area")
                .description("Only mine blocks within the defined area.")
                .defaultValue(true)
                .build()
        );

        pos1 = sgArea.add(new BlockPosSetting.Builder()
            .name("pos-1")
            .description("First corner of the mining area.")
            .defaultValue(BlockPos.ORIGIN)
            .visible(useArea::get)
            .build()
        );

        pos2 = sgArea.add(new BlockPosSetting.Builder()
            .name("pos-2")
            .description("Second corner of the mining area.")
            .defaultValue(BlockPos.ORIGIN)
            .visible(useArea::get)
            .build()
        );

        layerMining = sgArea.add(new BoolSetting.Builder()
            .name("layer-mining")
            .description("Mine area in layers from top to bottom.")
            .defaultValue(false)
            .visible(useArea::get)
            .build()
        );

        layerHeight = sgArea.add(new IntSetting.Builder()
            .name("layer-height")
            .description("Number of Y levels per layer.")
            .defaultValue(2)
            .min(1).max(5).sliderRange(1, 5)
            .visible(() -> useArea.get() && layerMining.get())
            .build()
        );

        topToBottom = sgArea.add(new BoolSetting.Builder()
            .name("top-to-bottom")
            .description("Mine from top to bottom (ON) or bottom to top (OFF).")
            .defaultValue(true)
            .visible(() -> useArea.get() && layerMining.get())
            .build()
        );

        layerClearPercent = sgArea.add(new IntSetting.Builder()
            .name("layer-clear-percent")
            .description("How much of the current layer has to be gone before the bot may drop to the next one. It does not drop the instant the threshold is met: it drops once the threshold is met AND there is nothing left to mine within reach, so it finishes the face around it and falls, instead of trekking across the mine picking off the last scattered blocks one at a time - the slowest and least human part of every layer. Mining a layer perfectly is not the goal; ~20 blocks a second is, and grazing the layer below on the way down is fine. A layer left with a remnant is written off and never returned to (the bot cannot climb back up), and when there is no layer left below it, the bot stands still and waits for the mine to reset rather than scavenging the last three blocks. 100 = mine every layer clean, exactly as before. 0 = mine what is in reach, then drop.")
            .defaultValue(75)
            .min(0).max(100).sliderRange(0, 100)
            .visible(() -> useArea.get() && layerMining.get())
            .build()
        );

        // --- Rotation ---

        rotate = sgRotation.add(new BoolSetting.Builder()
            .name("rotate")
            .description("Rotate towards blocks while mining. Walking always rotates toward the path.")
            .defaultValue(true)
            .build()
        );

        rotationSpeed = sgRotation.add(new DoubleSetting.Builder()
            .name("rotation-speed")
            .description("Walking/returning turn speed (degrees per tick). Mining now uses the time-based transition below.")
            .defaultValue(25.0)
            .min(1).max(180).sliderRange(1, 180)
            .build()
        );

        maxTurnSpeed = sgRotation.add(new DoubleSetting.Builder()
            .name("max-turn-speed")
            .description("Cap head-turn speed (degrees/second) for both mining AND walking/returning turns. Large or opposite turns are stretched to stay under it and start gently, so leaving a block to go to another target eases instead of snapping. 0 = no limit (old snap).")
            .defaultValue(320.0)
            .min(0).max(1000).sliderRange(60, 600)
            .visible(rotate::get)
            .build()
        );

        minPitch = sgRotation.add(new DoubleSetting.Builder()
            .name("min-pitch")
            .description("Minimum pitch (looking up). Negative = looking up. -90 = straight up.")
            .defaultValue(-60.0)
            .min(-90).max(0).sliderRange(-90, 0)
            .visible(rotate::get)
            .build()
        );

        maxPitch = sgRotation.add(new DoubleSetting.Builder()
            .name("max-pitch")
            .description("Maximum pitch (looking down). Positive = looking down. 90 = straight down.")
            .defaultValue(85.0)
            .min(0).max(90).sliderRange(0, 90)
            .visible(rotate::get)
            .build()
        );

        // --- Pathfinder ---

        usePathfinder = sgPathfinder.add(new BoolSetting.Builder()
            .name("use-pathfinder")
            .description("Use pathfinder to walk to mining area.")
            .defaultValue(false)
            .build()
        );

        autoWalk = sgPathfinder.add(new BoolSetting.Builder()
            .name("auto-walk")
            .description("Automatically walk along the path.")
            .defaultValue(true)
            .visible(usePathfinder::get)
            .build()
        );

        allowSprint = sgPathfinder.add(new BoolSetting.Builder()
            .name("allow-sprint")
            .description("Allow sprinting when walking to target.")
            .defaultValue(true)
            .visible(() -> usePathfinder.get() && autoWalk.get())
            .build()
        );

        sprintJumpDistance = sgPathfinder.add(new IntSetting.Builder()
            .name("sprint-jump-distance")
            .description("Hold jump while sprinting when the destination is FARTHER than this many blocks. Sprint-jumping is how a player actually crosses open ground, and the walker never did it: jump was wired only as a one-block climbing move, so a long trek and a one-block shuffle emitted the same keys. NOTE the scale: the block scan is a sphere of range*3 (13.5 blocks at the default range), so nothing is ever farther than that and the walk goes to a stand SPOT a couple of blocks nearer still - a threshold of 10 leaves a sliver of the world where a hop can fire and in practice it never does. 6 is about the outer half of a real trek. Raise range and this can rise with it. One landing in five is deliberately not jumped so the cadence is not a metronome. 0 = off; allow-sprint and allow-jump also both govern it, since a travel hop is a sprint and a jump.")
            .defaultValue(6)
            .min(0).max(48).sliderRange(0, 24)
            .build()
        );

        allowJump = sgPathfinder.add(new BoolSetting.Builder()
            .name("allow-jump")
            .description("Allow jumping when walking to a target. Only ever used to step up ONE block, with forward held so the body actually lands on it; taller obstacles are walked around, never jumped at. Applies to the simple walker too, not just the pathfinder - turn it off to keep the bot's feet on the ground entirely.")
            .defaultValue(true)
            .build()
        );

        maxDescentDepth = sgPathfinder.add(new IntSetting.Builder()
            .name("max-descent-depth")
            .description("How many layers below the TOP of the mine the bot may dig before descent is blocked. It then strip-mines the top band and lets the mine's reset teleport it back up, instead of boring to the bottom and stalling at ~1 BPS. If the band runs out of blocks in range it descends anyway (no lock-up). 0 disables the cap (legacy descent). Sweep mode, whenever layer-mining is not already bounding the descent.")
            .defaultValue(5)
            .min(0).max(64).sliderRange(0, 32)
            .visible(() -> feetBandGoverns())
            .build()
        );

        layerDwellTicks = sgPathfinder.add(new IntSetting.Builder()
            .name("layer-dwell-ticks")
            .description("How long (in ticks, 20 = 1s) the bot works a layer before dropping to the next, WHILE that layer still has reachable blocks left at or above your feet. max-descent-depth says how DEEP it may go and nothing said how FAST: with no brake the bot drills six layers in a second and strands itself at a worked-out bottom. Once the layer is spent within reach the dwell lifts at once and the bot digs down instead of trekking after the last scattered blocks - chasing crumbs is the slower answer and it is not what a player does. A short hard gap (12 ticks) between layers always applies, so the plunge stays impossible either way. 0 disables the brake. Sweep mode, whenever layer-mining is not already bounding the descent.")
            .defaultValue(60)
            .min(0).max(400).sliderRange(0, 200)
            .visible(() -> feetBandGoverns())
            .build()
        );

        useSneak = sgPathfinder.add(new BoolSetting.Builder()
            .name("use-sneak")
            .description("Hold sneak while mining (releases when jumping).")
            .defaultValue(false)
            .visible(usePathfinder::get)
            .build()
        );

        returnToArea = sgPathfinder.add(new BoolSetting.Builder()
            .name("return-to-area")
            .description("Automatically return to mining area if player leaves it.")
            .defaultValue(true)
            .visible(useArea::get)
            .build()
        );

        pauseMiningWhileMoving = sgPathfinder.add(new BoolSetting.Builder()
            .name("pause-mining-while-moving")
            .description("Don't mine while actively walking. Helps avoid anticheat detection.")
            .defaultValue(false)
            .visible(usePathfinder::get)
            .build()
        );

        creepIntoWall = sgPathfinder.add(new BoolSetting.Builder()
            .name("creep-into-wall")
            .description("Sweep mode: hold forward INTO the wall while mining so the face keeps feeding new blocks at ideal reach (this is what manual mining does — hold LMB AND walk forward, ~20 BPS). Without it the bot mines the static reachable strip then hands off to a WALKING reposition every ~0.5s (the \"spins more than it digs\" churn). Only pushes when a solid mineable block is right in front (never off ledges / while digging straight down). Auto-disabled while pause-mining-while-moving is on.")
            .defaultValue(true)
            .visible(() -> mineMode.get() == MineMode.Sweep)
            .build()
        );

        renderPath = sgPathfinder.add(new BoolSetting.Builder()
            .name("render-path")
            .description("Render the calculated path.")
            .defaultValue(true)
            .visible(usePathfinder::get)
            .build()
        );

        // --- Block Filter ---

        listMode = sgFilter.add(new EnumSetting.Builder<ListMode>()
            .name("list-mode")
            .description("Selection mode for block filter.")
            .defaultValue(ListMode.Blacklist)
            .build()
        );

        blacklist = sgFilter.add(new BlockListSetting.Builder()
            .name("blacklist")
            .description("Blocks that will NOT be mined.")
            .visible(() -> listMode.get() == ListMode.Blacklist)
            .build()
        );

        whitelist = sgFilter.add(new BlockListSetting.Builder()
            .name("whitelist")
            .description("Only these blocks will be mined.")
            .visible(() -> listMode.get() == ListMode.Whitelist)
            .build()
        );

        selectBlockBind = sgFilter.add(new KeybindSetting.Builder()
            .name("select-block-bind")
            .description("Adds the block you are looking at to the whitelist when this button is pressed.")
            .defaultValue(Keybind.none())
            .build()
        );

        // --- Failsafe ---
        //
        // Detect, confirm, then react — in that order and never faster. A detector only
        // ever raises a suspicion; a single randomised window decides what to do about
        // it. See the failsafe package for why each of those three stages exists.

        respectServerRotation = sgFailsafe.add(new BoolSetting.Builder()
            .name("respect-server-rotation")
            .description("When the server turns your head, let go of the camera instead of dragging it back. Independent of the failsafe below, and worth leaving on regardless: snapping back to the previous aim within ~40ms is not something a hand on a mouse does, and Grim's BadPacketsB flags a forced rotation the client never echoed. It is also what makes the rotation check below mean anything — a head that fights back always looks like it was never moved.")
            .defaultValue(true)
            .build()
        );

        failsafe = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe")
            .description("React when something happens that a grinding player would react to: the server turns your head, teleports you, or someone stands over you. Off means the module mines straight through all of it, which is what human review actually notices.")
            .defaultValue(true)
            .build()
        );

        failsafeReaction = sgFailsafe.add(new EnumSetting.Builder<FailsafeReaction>()
            .name("failsafe-reaction")
            .description("Pause: drop everything for the hold below, then carry on by itself. Disable: switch the module off. AlertOnly: report and keep mining — use it to tune the thresholds against a live server before trusting the reaction.")
            .defaultValue(FailsafeReaction.Pause)
            .visible(failsafe::get)
            .build()
        );

        failsafeRotationCheck = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-rotation")
            .description("Trip when a server-forced rotation is still in effect after the confirmation window. The classic staff probe.")
            .defaultValue(true)
            .visible(failsafe::get)
            .build()
        );

        failsafeTeleportCheck = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-teleport")
            .description("Trip when the server moves you WITHIN THE SAME WORLD and you are still displaced afterwards. A move to another world is handled by failsafe-world-change instead, because coordinates in two worlds cannot be compared. Two distances apply: a teleport that leaves you inside your mining area has to be a long one (a mine that resets by teleporting you must not read as an intervention), while one that throws you out of the area counts at a much shorter distance. \"Inside the area\" is tested horizontally only (X/Z) — the reset's vertical lift is never treated as leaving, but a staff /tp that moves you sideways is.")
            .defaultValue(true)
            .visible(failsafe::get)
            .build()
        );

        failsafeProximityCheck = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-player-nearby")
            .description("Trip when another player has stood close for the hold time. OFF by default: on a shared public mine somebody is always nearby, and pausing every few minutes is a pattern of its own.")
            .defaultValue(false)
            .visible(failsafe::get)
            .build()
        );

        failsafeWorldChangeCheck = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-world-change")
            .description("Trip when the world under you changes — a warp to another world of the same server, a dimension change, a proxy hop to another backend, a full rejoin. This is also what catches a teleport ACROSS worlds; the teleport check above only sees moves inside one.")
            .defaultValue(true)
            .visible(failsafe::get)
            .build()
        );

        failsafeDesktopAlert = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-desktop-alert")
            .description("Pop a native OS notification with a sound when a failsafe trips — macOS Notification Center, Windows toast. Fires whatever the reaction is, and independently of the Discord notifications, so it works with no bot configured. This is the one that reaches you when the game is minimised.")
            .defaultValue(false)
            .visible(failsafe::get)
            .build()
        );

        failsafeServerScreenCheck = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-server-screen")
            .description("Trip when the SERVER opens a container on you — a captcha, a check panel, a verify menu. Your own inventory sends no such packet, so this only ever fires on something somebody opened.")
            .defaultValue(true)
            .visible(failsafe::get)
            .build()
        );

        failsafeChatCheck = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-chat")
            .description("Trip when a chat line names you, or matches one of the keywords below. On a live server this is the FIRST thing that happens — somebody types your name long before anybody turns your head. OFF by default because the false positives are server-specific: an auto-sell plugin broadcasting your name every minute would wedge the module. If that happens the trigger disarms itself for the session and says so.")
            .defaultValue(false)
            .visible(failsafe::get)
            .build()
        );

        failsafeChatKeywordList = sgFailsafe.add(new StringListSetting.Builder()
            .name("failsafe-chat-keywords")
            .description("Extra triggers for the check above, each a Java regular expression matched anywhere in a line, ignoring case. Your own name always counts and does not need listing. Keep these NARROW — this list stops the module, unlike the notify list which only sends a message.")
            .defaultValue(List.of())
            .visible(() -> failsafe.get() && failsafeChatCheck.get())
            .build()
        );

        // --- Render ---

        render = sgRender.add(new BoolSetting.Builder()
            .name("render")
            .description("Render the block being mined and area.")
            .defaultValue(true)
            .build()
        );

        renderBlocksToMine = sgRender.add(new BoolSetting.Builder()
            .name("render-blocks-to-mine")
            .description("Render all blocks in the mining list.")
            .defaultValue(false)
            .visible(render::get)
            .build()
        );

        renderCurrentTarget = sgRender.add(new BoolSetting.Builder()
            .name("render-current-target")
            .description("Render the block currently being mined.")
            .defaultValue(true)
            .visible(render::get)
            .build()
        );

        renderNextTarget = sgRender.add(new BoolSetting.Builder()
            .name("render-next-target")
            .description("Render the next block to walk to when no reachable blocks nearby.")
            .defaultValue(true)
            .visible(render::get)
            .build()
        );

        renderArea = sgRender.add(new BoolSetting.Builder()
            .name("render-area")
            .description("Render the mining area.")
            .defaultValue(true)
            .visible(() -> render.get() && useArea.get())
            .build()
        );

        shapeMode = sgRender.add(new EnumSetting.Builder<ShapeMode>()
            .name("shape-mode")
            .description("How the shapes are rendered.")
            .defaultValue(ShapeMode.Both)
            .visible(render::get)
            .build()
        );

        // --- Session ---
        //
        // A budget, not a stopwatch. See SessionLimitPolicy for why it has to survive a
        // toggle: /pause from Discord, a failsafe Pause and a reconnect all stop and
        // start this module, and a per-activation timer would never reach the limit.

        sessionLimitHours = sgSession.add(new DoubleSetting.Builder()
            .name("session-limit-hours")
            .description("Stop after this many hours of module uptime: the miner stands down, runs session-end-commands and switches itself off. Fractions work - 0.5 is half an hour. The budget ACCUMULATES across toggles (a /pause from Discord, a failsafe pause, a reconnect) and only resets once the limit has fired, so stopping and starting is not a way to get a fresh session. 0 = no limit.")
            .defaultValue(0.0)
            .min(0).max(24).sliderRange(0, 12)
            .build()
        );

        sessionEndCommands = sgSession.add(new StringListSetting.Builder()
            .name("session-end-commands")
            .description("What to run when the hours above run out, one line per second, before the module switches off. A line starting with / is a server command, a line starting with . is a Meteor command (.disconnect, .toggle <module>), anything else is said in chat. ONLY the time limit runs these - a manual toggle, /stop from Discord and a failsafe Disable do not.")
            .defaultValue(List.of())
            .visible(() -> sessionLimitHours.get() > 0)
            .build()
        );

        // --- Notifications ---
        //
        // Built LAST, exactly where it was declared in the module: the notify
        // settings are registered by NotifySettings' own constructor, and the
        // order they land in is the order the GUI shows them.
        notify = new NotifySettings(sgNotify);
    }

    /**
     * The "snug against the mass" distance: close enough that a full-range sweep
     * from here buries the range sphere in the mass and clears a big chunk,
     * instead of scraping the nearest face at the edge of reach.
     *
     * <p>Derived, not stored — {@code range} is a live setting and this must
     * follow it.
     */
    public double nearMassGate() {
        return Math.max(2.5, range.get() * 0.6);
    }

    /**
     * Whether the feet-anchored vertical regime — scan band, depth cap, layer dwell —
     * governs for the current settings. @see VerticalBoundsPolicy
     *
     * <p>Lives here so the two sliders' visibility, the runtime gates and the diag
     * token all read the same predicate. Four hand-written copies of it are what let
     * use-area-without-layer-mining fall through every vertical control at once.
     */
    public boolean feetBandGoverns() {
        return VerticalBoundsPolicy.feetBandGoverns(
            mineMode.get() == MineMode.Sweep, useArea.get(), layerMining.get());
    }

    /** The failsafe chat triggers, compiled. Mirrors NotifySettings' cache: chat is
     *  spammy and a Pattern.compile per entry per line is work this does not need. */
    public ChatKeywords failsafeChatKeywords() {
        compiledFailsafeKeywords = compiledFailsafeKeywords.updatedFor(failsafeChatKeywordList.get());
        return compiledFailsafeKeywords;
    }
}
