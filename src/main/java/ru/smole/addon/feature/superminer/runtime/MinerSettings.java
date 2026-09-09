package ru.smole.addon.feature.superminer.runtime;

import java.util.List;
import java.util.Objects;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.BlockListSetting;
import meteordevelopment.meteorclient.settings.BlockPosSetting;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.KeybindSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.Settings;
import meteordevelopment.meteorclient.settings.StringListSetting;
import meteordevelopment.meteorclient.utils.misc.Keybind;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import ru.smole.addon.feature.superminer.AimCorrection;
import ru.smole.addon.feature.superminer.DriftField;
import ru.smole.addon.feature.superminer.ListMode;
import ru.smole.addon.feature.superminer.MineMode;
import ru.smole.addon.feature.superminer.RotationMode;
import ru.smole.addon.feature.superminer.SweepPattern;
import ru.smole.addon.feature.superminer.failsafe.FailsafeReaction;
import ru.smole.addon.feature.superminer.notify.ChatKeywords;
import ru.smole.addon.feature.superminer.notify.NotifySettings;

public final class MinerSettings {
    /**
     * Which module this panel belongs to. The miner shows every knob; the forager is a
     * SuperMiner in Hold mode with the block filter replaced by tree kinds, so it hides the
     * knobs that would contradict that and defaults the two that matter. No logic reads the
     * profile — only defaults and visibility do.
     */
    public enum Profile {
        MINER("SM", MineMode.Sweep, true),
        FORAGER("AF", MineMode.Hold, false);

        /** The two letters in front of every diagnostics line: {@code [SM diag]}, {@code [AF diag]}. */
        public final String diagTag;
        public final MineMode mineMode;
        /** Whether the mining-only knobs (mode, tools, block filter, scan band) are shown. */
        public final boolean minerKnobs;

        Profile(String diagTag, MineMode mineMode, boolean minerKnobs) {
            this.diagTag = diagTag;
            this.mineMode = mineMode;
            this.minerKnobs = minerKnobs;
        }
    }

    public final Profile profile;
    private final SettingGroup sgGeneral;
    private final SettingGroup sgArea;
    private final SettingGroup sgRotation;
    private final SettingGroup sgPathfinder;
    private final SettingGroup sgFilter;
    private final SettingGroup sgFailsafe;
    private final SettingGroup sgNotify;
    private final SettingGroup sgRender;
    private final SettingGroup sgSession;
    public final Setting<MineMode> mineMode;
    public final Setting<Double> sweepSpeed;
    public final Setting<SweepPattern> sweepPattern;
    public final Setting<AimCorrection> sweepCorrection;
    public final Setting<Boolean> diagnostics;
    public final Setting<Boolean> debugObserveManual;
    public final Setting<Double> range;
    public final Setting<Double> searchRange;
    public final Setting<Double> driftBias;
    public final Setting<Integer> driftLeftover;
    public final Setting<Integer> scanHeight;
    public final Setting<Boolean> autoTool;
    public final Setting<Boolean> packetBreak;
    public final Setting<Boolean> crumbStop;
    public final Setting<Boolean> onlyPickaxe;
    public final Setting<Boolean> useArea;
    public final Setting<BlockPos> pos1;
    public final Setting<BlockPos> pos2;
    public final Setting<Boolean> rotate;
    public final Setting<RotationMode> rotationMode;
    public final Setting<Double> maxTurnSpeed;
    public final Setting<Double> minPitch;
    public final Setting<Double> maxPitch;
    public final Setting<Boolean> usePathfinder;
    public final Setting<Boolean> autoWalk;
    public final Setting<Boolean> allowSprint;
    public final Setting<Boolean> allowJump;
    public final Setting<Integer> maxDescentDepth;
    public final Setting<Boolean> useSneak;
    public final Setting<Boolean> returnToArea;
    public final Setting<Boolean> pauseMiningWhileMoving;
    public final Setting<Boolean> creepIntoWall;
    public final Setting<Boolean> climbSteps;
    public final Setting<Boolean> allowLadders;
    public final Setting<Boolean> renderPath;
    public final Setting<ListMode> listMode;
    public final Setting<List<Block>> blacklist;
    public final Setting<List<Block>> whitelist;
    public final Setting<Keybind> selectBlockBind;
    public final Setting<Boolean> respectServerRotation;
    public final Setting<Boolean> failsafe;
    public final Setting<FailsafeReaction> failsafeReaction;
    public final Setting<Boolean> failsafeRotationCheck;
    public final Setting<Boolean> failsafeTeleportCheck;
    public final Setting<Boolean> failsafeProximityCheck;
    public final Setting<Boolean> failsafeIgnoreFriends;
    public final Setting<Boolean> failsafeWorldChangeCheck;
    public final Setting<Boolean> failsafeDesktopAlert;
    public final Setting<Boolean> failsafeServerScreenCheck;
    public final Setting<Boolean> failsafeChatCheck;
    public final Setting<Boolean> failsafeMiningFatigueCheck;
    public final Setting<List<String>> failsafeChatKeywordList;
    public final Setting<List<String>> failsafeCommands;
    private ChatKeywords compiledFailsafeKeywords;
    public final Setting<Boolean> render;
    public final Setting<Boolean> renderBlocksToMine;
    public final Setting<ShapeMode> shapeMode;
    public final Setting<Double> sessionLimitHours;
    public final Setting<List<String>> sessionEndCommands;
    public final NotifySettings notify;

    public MinerSettings(Settings settings) {
        this(settings, Profile.MINER);
    }

    public MinerSettings(Settings settings, Profile profile) {
        this.profile = profile;
        compiledFailsafeKeywords = ChatKeywords.NONE;
        sgGeneral = settings.getDefaultGroup();
        sgArea = settings.createGroup("Mining Area");
        sgRotation = settings.createGroup("Rotation");
        sgPathfinder = settings.createGroup("Pathfinder");
        sgFilter = settings.createGroup("Block Filter");
        sgFailsafe = settings.createGroup("Failsafe");
        sgNotify = settings.createGroup("Notifications");
        sgRender = settings.createGroup("Render");
        sgSession = settings.createGroup("Session");
        mineMode = sgGeneral.add(new EnumSetting.Builder<MineMode>()
            .name("mine-mode")
            .description("Sweep = max throughput: the head glides across the mass at a constant speed with LMB held, breaking blocks as the crosshair crosses them (like a human sweeping) instead of aiming at each block one at a time — much faster in dense areas, but the least human-like. Hold = the plain fallback: pick one block, hold LMB on it until it breaks, then pick the next. Sweep is the default because it is the only mode that reaches the vanilla ceiling (~18-20 BPS against Hold's ~5-7).")
            .defaultValue(profile.mineMode)
            .visible(() -> profile.minerKnobs)
            .build()
        );
        sweepSpeed = sgRotation.add(new DoubleSetting.Builder()
            .name("sweep-speed")
            .description("Sweep mode only: constant head speed (degrees/second) gliding across the mass. Vanilla breaks at most one block PER TICK (20/s), so the goal is to advance ~one block per tick: too low re-mines the same block, too high skips blocks between ticks. Measured manual mining sweeps at ~450-550 deg/s for ~20 BPS. Tune up until BPS peaks, then back off. Not limited by max-turn-speed.")
            .defaultValue(500.0)
            .min(60.0)
            .max(1200.0)
            .sliderRange(120.0, 900.0)
            .visible(() -> mineMode.get() == MineMode.Sweep)
            .build()
        );
        sweepPattern = sgRotation.add(new EnumSetting.Builder<SweepPattern>()
            .name("sweep-pattern")
            .description("Sweep mode: which way a chain of targets runs. Linear steps along the cardinal you are facing - away from you, into the mass, driving a corridor. Horizontal steps across it, along the row at your level, shaving a face.")
            .defaultValue(SweepPattern.Horizontal)
            .visible(() -> mineMode.get() == MineMode.Sweep)
            .build()
        );
        sweepCorrection = sgRotation.add(new EnumSetting.Builder<AimCorrection>()
            .name("sweep-correction")
            .description("Sweep mode: how hard the head holds a target. Focused is what ships - a block the glide cannot take in passing (smaller than the arrival tolerance, or slower than one tick) is latched until it breaks. Free never latches: the head follows the chain and takes whatever it crosses, which is faster on a mine that one-shots and loses every slow block on one that does not. Targeted latches like Focused and additionally stills the humaniser whenever break progress is held.")
            .defaultValue(AimCorrection.Focused)
            .visible(() -> mineMode.get() == MineMode.Sweep)
            .build()
        );
        driftBias = sgRotation.add(new DoubleSetting.Builder()
            .name("drift-bias")
            .description("Degrees of extra head travel per block the miner may spend on picking a block that is not strictly the cheapest. It buys variation over MINUTES: a preference direction drifts on a three-minute time constant, so the face advances on a heading that wanders instead of an axis, layers come out ragged instead of planed, and two sessions on the same geometry do not dig the same hole. There IS a free band to spend it from, and it is worth knowing where the edges are. A hop from one block to the next on the same face is small -- 16.3 degrees at a three-block stand-off -- and a turn that small opens no eased stroke and hits no cap, so the head crosses it at the flat sweep-speed, 25 degrees a tick at the shipped 500 (this is the same fact sweep-speed states as \"Not limited by max-turn-speed\"). That leaves about 8.7 degrees before the turn costs a whole extra tick per block, and about 18.7 before it would cross the 35-degree threshold where a stroke starts easing and the head slows down instead. Standing closer eats the band fast, because a nearer block subtends a wider angle: at two blocks only 2.4 degrees are free, and at one block the hop alone is already over budget. It defaults to 0 anyway, and not because the band is imaginary -- because nobody has MEASURED it in the field, and the arithmetic behind it has been got wrong twice on paper. Raise it with the diagnostics on: read BPS against their own computed ceiling at 0, raise it, read again. Zero turns the drift off entirely and reproduces the old block ordering exactly.")
            .defaultValue(DriftField.DEFAULT_BIAS_DEG)
            .min(0.0)
            .max(20.0)
            .sliderRange(0.0, 20.0)
            .visible(() -> mineMode.get() == MineMode.Sweep)
            .build()
        );
        driftLeftover = sgRotation.add(new IntSetting.Builder()
            .name("drift-leftover")
            .description("How many still-reachable blocks above the miner it may leave behind before it digs down. 0 is the old behaviour exactly -- the miner descends only once nothing reachable remains above it, so every layer comes out planed flat, and that is why an excavation reads as machined from the surface down. Above 0 the threshold itself drifts, on the same three-minute clock as drift-bias: a stretch of mining leaves a couple of blocks standing, the next clears the layer completely, and the shape stops repeating. What it costs is the one cost the angular budget does NOT cover -- a leftover is collected on a later pass, and the walk back up is real travel that no ceiling arithmetic pays for. Three is the ceiling because a block still visible from the layer below is one the miner picks up on the way past; more than that is not variation, it is a second excavation. Defaults to 0 so the walk-back cost is opted into deliberately, after watching what it does to blocks per second, rather than shipped on by a guess.")
            .defaultValue(0)
            .min(0)
            .max(DescentGovernor.DESCEND_LEFTOVER_DRIFT_MAX)
            .sliderRange(0, DescentGovernor.DESCEND_LEFTOVER_DRIFT_MAX)
            .visible(() -> mineMode.get() == MineMode.Sweep)
            .build()
        );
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
            .visible(() -> profile.minerKnobs)
            .build()
        );
        range = sgGeneral.add(new DoubleSetting.Builder()
            .name("range")
            .description("Maximum range to mine blocks.")
            .defaultValue(4.5)
            .min(1.0)
            .max(6.0)
            .sliderRange(1.0, 6.0)
            .build()
        );
        searchRange = sgGeneral.add(new DoubleSetting.Builder()
            .name("search-range")
            .description("How far to LOOK for work, as opposed to how far to reach for it. Everything the module can see lives inside this sphere: the sweep's candidates, the crumb-stop count, and — the reason to raise it — the cluster the walker picks as somewhere worth going. Was hard-wired at range*3 (13.5 blocks at the default range), which is close enough that a mine face a room away simply did not exist and the miner parked on crumbs instead of walking to it. The scan is throttled and vertically banded, so the cost is a wider ring rather than a bigger cube, but it is still quadratic in this number — a value far above the size of the mass you actually work is paid for every rescan and buys nothing.")
            .defaultValue(20.0)
            .min(6.0)
            .max(48.0)
            .sliderRange(6.0, 48.0)
            .build()
        );
        scanHeight = sgGeneral.add(new IntSetting.Builder()
            .name("scan-height")
            .description("Layers above the feet the free-mining scan keeps. This is what the module can SEE upward, not what it can reach — reach is `range`. It was hard-wired at 3, and 3 is why the miner runs around looking for mass that is plainly overhead: a wall four blocks up did not exist for it. Measured 2026-08-20 over 777 windows — in the 314 windows where the ascent refused with `off:state` (walking or idle), the mass overhead read 1, because the band ended before the wall began. The band exists for a reason and raising it has a cost: it was added to stop the selectors nominating a walk target ten blocks overhead that the vertical brakes then had to argue back down one at a time. Below the feet is unchanged and stays at 3 — the descent trigger probes exactly that far to prove the column is solid.")
            .defaultValue(8)
            .min(3)
            .max(24)
            .sliderRange(3, 24)
            .visible(() -> profile.minerKnobs)
            .build()
        );
        autoTool = sgGeneral.add(new BoolSetting.Builder()
            .name("auto-tool")
            .description("Swap to the hotbar slot that breaks the target fastest. Only ever BETWEEN breaks: vanilla compares the held stack when deciding whether a break is the same break, so a mid-break swap throws away the progress already paid for and puts an item-change packet inside a dig sequence. Supersedes only-pickaxe, which is a gate rather than a choice.")
            .defaultValue(false)
            .visible(() -> profile.minerKnobs)
            .build()
        );
        packetBreak = sgGeneral.add(new BoolSetting.Builder()
            .name("packet-break")
            .description("Sweep only. Break the block the sweep CHOSE, by naming it, instead of waiting for the crosshair to glide onto it. Vanilla breaks only what the crosshair rests on, so throughput is capped by crosshair arrivals — measured at 0.39 blocks per mining tick against a ceiling of 1.0, with the missing 61% spent inside vanilla's post-break window, on air, on protected geometry, or in flight between blocks. Naming the block skips all four AND vanilla's five-tick post-break window, which startDestroyBlock does not read. Applies only to blocks the tool breaks in one hit; anything it grinds stays on the crosshair, because raising THAT cadence is what an anticheat's fast-break check is for. The head keeps gliding exactly as before, so this buys throughput without making the rotation any less human.")
            .defaultValue(false)
            .visible(() -> mineMode.get() == MineMode.Sweep)
            .build()
        );
        crumbStop = sgGeneral.add(new BoolSetting.Builder()
            .name("crumb-stop")
            .description("Sweep mode: stop entirely once only scattered leftovers remain in scan range, instead of picking them off. It exists on the reasoning that grinding crumbs is a tell -- a judgement, not a measurement, and standing still is a louder one. Off by default under the throughput-first policy: leftovers are blocks, and the strand escape now detects a wedged body by whether it is PRODUCING rather than by what its pool looks like, so nothing depends on this to notice trouble.")
            .defaultValue(false)
            .visible(() -> mineMode.get() == MineMode.Sweep)
            .build()
        );

        onlyPickaxe = sgGeneral.add(new BoolSetting.Builder()
            .name("only-pickaxe")
            .description("Only mine when holding a pickaxe.")
            .defaultValue(profile.minerKnobs)
            .visible(() -> profile.minerKnobs && !autoTool.get())
            .build()
        );
        useArea = sgArea.add(new BoolSetting.Builder()
            .name("use-area")
            .description("Only mine blocks within the defined area.")
            .defaultValue(true)
            .build()
        );
        pos1 = sgArea.add(new BlockPosSetting.Builder()
            .name("pos-1")
            .description("First corner of the mining area.")
            .defaultValue(BlockPos.ZERO)
            .visible(useArea::get)
            .build()
        );
        pos2 = sgArea.add(new BlockPosSetting.Builder()
            .name("pos-2")
            .description("Second corner of the mining area.")
            .defaultValue(BlockPos.ZERO)
            .visible(useArea::get)
            .build()
        );
        rotate = sgRotation.add(new BoolSetting.Builder()
            .name("rotate")
            .description("Rotate towards blocks while mining. Walking always rotates toward the path.")
            .defaultValue(true)
            .build()
        );
        rotationMode = sgRotation.add(new EnumSetting.Builder<RotationMode>()
            .name("rotation-mode")
            .description("Client = the miner turns the player: the camera follows and vanilla breaks whatever the crosshair is on. Silent = the aim leaves only in the movement packet, the camera stays yours, and the miner drives the break itself. Client is the default because only the server can say whether Silent's packet stream reads as human.")
            .defaultValue(RotationMode.Client)
            .visible(rotate::get)
            .build()
        );
        maxTurnSpeed = sgRotation.add(new DoubleSetting.Builder()
            .name("max-turn-speed")
            .description("Cap head-turn speed (degrees/second) for both mining AND walking/returning turns. Large or opposite turns are stretched to stay under it and start gently, so leaving a block to go to another target eases instead of snapping. 0 = no limit (old snap).")
            .defaultValue(320.0)
            .min(0.0)
            .max(1000.0)
            .sliderRange(60.0, 600.0)
            .visible(rotate::get)
            .build()
        );
        minPitch = sgRotation.add(new DoubleSetting.Builder()
            .name("min-pitch")
            .description("Minimum pitch (looking up). Negative = looking up. -90 = straight up.")
            .defaultValue(-60.0)
            .min(-90.0)
            .max(0.0)
            .sliderRange(-90.0, 0.0)
            .visible(rotate::get)
            .build()
        );
        maxPitch = sgRotation.add(new DoubleSetting.Builder()
            .name("max-pitch")
            .description("Maximum pitch (looking down). Positive = looking down. 90 = straight down.")
            .defaultValue(85.0)
            .min(0.0)
            .max(90.0)
            .sliderRange(0.0, 90.0)
            .visible(rotate::get)
            .build()
        );
        usePathfinder = sgPathfinder.add(new BoolSetting.Builder()
            .name("use-pathfinder")
            .description("Use pathfinder to walk to mining area. On by default: a reposition inside a mine is usually flat or one block up, and that case takes the direct fast-path rather than A* anyway, so what this actually buys is a route around the obstacle the fast-path cannot cross.")
            .defaultValue(true)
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
        allowJump = sgPathfinder.add(new BoolSetting.Builder()
            .name("allow-jump")
            .description("Allow jumping when walking to a target. Only ever used to step up ONE block, with forward held so the body actually lands on it; taller obstacles are walked around, never jumped at. Applies to the simple walker too, not just the pathfinder - turn it off to keep the bot's feet on the ground entirely.")
            .defaultValue(true)
            .build()
        );
        maxDescentDepth = sgPathfinder.add(new IntSetting.Builder()
            .name("max-descent-depth")
            .description("How many layers below the TOP of the mine the bot may dig before descent is blocked. It then strip-mines the top band and lets the mine's reset teleport it back up, instead of boring to the bottom and stalling at ~1 BPS. If the band runs out of blocks in range it descends anyway (no lock-up). 0 disables the cap (legacy descent). Sweep mode only. Raised from 5 to 16 on 2026-08-20: at 5 the miner wedged on top of the mass it wanted - measured `depth 5/5 c100%` with `asc arm m0/0/42`, forty-two blocks of mass BELOW the feet, nothing above, the floor refused by this cap and the only reachable work a scatter of blocks it picked off one at a time at 50-150 degrees of head swing. A cap smaller than the seam is a cap that refuses the whole seam.")
            .defaultValue(16)
            .min(0)
            .max(64)
            .sliderRange(0, 32)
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
            .description("Sweep mode: hold forward INTO the wall while mining so the face keeps feeding new blocks at ideal reach (this is what manual mining does — hold LMB AND walk forward, ~20 BPS). Without it the bot mines the static reachable strip then hands off to a WALKING reposition every ~0.5s (the \"spins more than it digs\" churn). Only pushes when a solid mineable block is right in front, and never into a drop deeper than the pathfinder itself will route (3 blocks) — the face it is walking at can be four blocks out with a hole in between, which is how the body used to fall out of a holey mass and strand. Shallow steps down stay free: refusing those was measured at a third of the throughput. Auto-disabled while pause-mining-while-moving is on.")
            .defaultValue(true)
            .visible(() -> mineMode.get() == MineMode.Sweep)
            .build()
        );
        climbSteps = sgPathfinder.add(new BoolSetting.Builder()
            .name("climb-steps")
            .description("Let the bot gain a layer while mining: it compares how much mineable mass sits above its feet, at them, and below them, and climbs when the mass above wins that comparison, or when the depth cap has bottomed out and needs somewhere to go. To do it, it clears the two blocks above the block in front and the one over its own head, then steps up onto what is left. Three ordinary breaks and one jump - it never goes anywhere to climb, it only climbs where it is already digging. The layer-dwell-ticks pace governs it exactly as it governs digging down, so it cannot ride up and down. Sweep mode only.")
            .defaultValue(true)
            .visible(() -> feetBandGoverns())
            .build()
        );
        allowLadders = sgPathfinder.add(new BoolSetting.Builder()
            .name("allow-ladders")
            .description("Climb a ladder or vine beside the body instead of carving a step. It is the cheapest way up there is — nothing breaks, and vanilla lifts the body at 0.2 a tick for as long as something presses in — and it is the answer to the ascent reporting `arm`, which means the trigger fired and no column could be carved: 123 of 777 windows measured 2026-08-20, at a mean depth of 7 against a limit of 5 with the depth cap engaged in 97%. Off means the ascent only ever carves, which is the behaviour before 2026-08-20.")
            .defaultValue(true)
            .visible(climbSteps::get)
            .build()
        );
        renderPath = sgPathfinder.add(new BoolSetting.Builder()
            .name("render-path")
            .description("Render the calculated path.")
            .defaultValue(true)
            .visible(usePathfinder::get)
            .build()
        );
        listMode = sgFilter.add(new EnumSetting.Builder<ListMode>()
            .name("list-mode")
            .description("Selection mode for block filter.")
            .defaultValue(ListMode.Blacklist)
            .visible(() -> profile.minerKnobs)
            .build()
        );
        blacklist = sgFilter.add(new BlockListSetting.Builder()
            .name("blacklist")
            .description("Blocks that will NOT be mined.")
            .visible(() -> profile.minerKnobs && listMode.get() == ListMode.Blacklist)
            .build()
        );
        whitelist = sgFilter.add(new BlockListSetting.Builder()
            .name("whitelist")
            .description("Only these blocks will be mined.")
            .visible(() -> profile.minerKnobs && listMode.get() == ListMode.Whitelist)
            .build()
        );
        selectBlockBind = sgFilter.add(new KeybindSetting.Builder()
            .name("select-block-bind")
            .description("Adds the block you are looking at to the whitelist when this button is pressed.")
            .defaultValue(Keybind.none())
            .visible(() -> profile.minerKnobs)
            .build()
        );
        respectServerRotation = sgFailsafe.add(new BoolSetting.Builder()
            .name("respect-server-rotation")
            .description("When the server turns your head, let go of the camera instead of dragging it back. Independent of the failsafe below, and worth leaving on regardless: snapping back to the previous aim within ~40ms is not something a hand on a mouse does, and Grim's BadPacketsB flags a forced rotation the client never echoed. It is also what makes the rotation check below mean anything — a head that fights back always looks like it was never moved.")
            .defaultValue(true)
            .build()
        );
        failsafe = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe")
            .description("React when something happens that a grinding player would react to: the server turns your head, teleports you, drops Mining Fatigue on you, or someone stands over you. Off means the module mines straight through all of it, which is what human review actually notices.")
            .defaultValue(true)
            .build()
        );
        failsafeReaction = sgFailsafe.add(new EnumSetting.Builder<FailsafeReaction>()
            .name("failsafe-reaction")
            .description("What the whole group does by default. Pause: drop everything for the hold below, then carry on by itself. Disable: switch the module off. AlertOnly: report and keep mining — use it to tune the thresholds against a live server before trusting the reaction. Every check below reacts this way; the per-check override rows are gone, because every one of them sat on Default and resolved to exactly this.")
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
        failsafeIgnoreFriends = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-ignore-friends")
            .description("Do not count players on your Meteor friends list toward failsafe-player-nearby. The detector exists to catch somebody watching, and a friend standing in a shared mine is the one nearby player who is not that. Note that Meteor matches a friend by NAME, not by UUID: on a server with nick or disguise plugins a stranger wearing a friend's name inherits the exemption, so turn this off there.")
            .defaultValue(true)
            .visible(() -> failsafe.get() && failsafeProximityCheck.get())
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
            .description("Pop a native OS notification with a sound when a failsafe trips — macOS Notification Center, Windows toast. Fires whatever the reaction is, and independently of the Discord notifications, so it works with no bot configured. This is the one that reaches you when the game is minimised, which is why it is on: it costs nothing when nothing trips, and a tripped failsafe nobody sees is a session spent paused.")
            .defaultValue(true)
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
            .description("Trip when a chat line names you, or matches one of the keywords below. On a live server this is the FIRST thing that happens — somebody types your name long before anybody turns your head, so it is on by default. The false positives are server-specific: an auto-sell plugin broadcasting your name every minute would otherwise wedge the module, and the trigger disarms itself for the session and says so when it sees that. Keep the keyword list below narrow, or turn this off outright on a server that shouts your name.")
            .defaultValue(true)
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
        failsafeMiningFatigueCheck = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-mining-fatigue")
            .description("Trip while Mining Fatigue is on you. Nothing in a mine of one-hit blocks applies it by accident, so it arrived because somebody sent it — and it is the cheapest anti-macro probe a server has, because a player notices instantly while a macro keeps swinging at the same cadence into blocks that no longer break. It also invalidates every break time the module has computed: the debuff is folded into the vanilla break speed, so a client finishing breaks on its old schedule is claiming a speed the server can prove it did not have. Any level counts — Fatigue I is already enough to turn a one-hit block into a multi-tick one. While the reaction is a Pause that expires with the effect still on you, it simply trips again, and the usual escalation decides when repeats have gone on long enough.")
            .defaultValue(true)
            .visible(failsafe::get)
            .build()
        );
        failsafeCommands = sgFailsafe.add(new StringListSetting.Builder()
            .name("failsafe-commands")
            .description("What to type when a failsafe trips, one line per second. A line starting with / is a server command, a line starting with . is a Meteor command (.disconnect, .toggle <module>), anything else is said in chat. Runs on a Pause and on a Disable, but NOT on AlertOnly - that mode exists to watch the thresholds without the module doing anything. A Disable waits for the whole list before switching off, so a .disconnect placed first means the lines after it are never typed. One list per episode: a trip that lands while the failsafe still holds control from the one that armed the list - including a repeat trip from someone still standing there - does not retype it; a Disable still switches the module off. Once control is released and mining resumes, the next trip runs the list again.")
            .defaultValue(List.of())
            .visible(failsafe::get)
            .build()
        );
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
        shapeMode = sgRender.add(new EnumSetting.Builder<ShapeMode>()
            .name("shape-mode")
            .description("How the shapes are rendered.")
            .defaultValue(ShapeMode.Both)
            .visible(render::get)
            .build()
        );
        sessionLimitHours = sgSession.add(new DoubleSetting.Builder()
            .name("session-limit-hours")
            .description("Stop after this many hours of module uptime: the miner stands down, runs session-end-commands and switches itself off. Fractions work - 0.5 is half an hour. The budget ACCUMULATES across toggles (a /pause from Discord, a failsafe pause, a reconnect) and only resets once the limit has fired, so stopping and starting is not a way to get a fresh session. Defaults to 3.5 hours because an unbounded session is the one thing a log review always sees; 0 = no limit.")
            .defaultValue(3.5)
            .min(0.0)
            .max(24.0)
            .sliderRange(0.0, 12.0)
            .build()
        );
        sessionEndCommands = sgSession.add(new StringListSetting.Builder()
            .name("session-end-commands")
            .description("What to run when the hours above run out, one line per second, before the module switches off. A line starting with / is a server command, a line starting with . is a Meteor command (.disconnect, .toggle <module>), anything else is said in chat. ONLY the time limit runs these - a manual toggle and /stop from Discord do not, and the failsafe has its own failsafe-commands list.")
            .defaultValue(List.of())
            .visible(() -> (Double)sessionLimitHours.get() > 0.0)
            .build()
        );
        notify = new NotifySettings(sgNotify);
    }

    public double nearMassGate() {
        return Math.max(2.5, range.get() * 0.6);
    }

    public boolean feetBandGoverns() {
        return mineMode.get() == MineMode.Sweep;
    }

    public ChatKeywords failsafeChatKeywords() {
        compiledFailsafeKeywords = compiledFailsafeKeywords.updatedFor(failsafeChatKeywordList.get());
        return compiledFailsafeKeywords;
    }

    /** True while the miner owns the outgoing rotation instead of the player's. */
    public boolean silent() {
        return rotate.get() && rotationMode.get() == RotationMode.Silent;
    }
}
