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
import ru.smole.addon.feature.superminer.ListMode;
import ru.smole.addon.feature.superminer.MineMode;
import ru.smole.addon.feature.superminer.RotationMode;
import ru.smole.addon.feature.superminer.SweepPattern;
import ru.smole.addon.feature.superminer.failsafe.FailsafeReaction;
import ru.smole.addon.feature.superminer.failsafe.ReactionOverride;
import ru.smole.addon.feature.superminer.notify.ChatKeywords;
import ru.smole.addon.feature.superminer.notify.NotifySettings;

public final class MinerSettings {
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
   public final Setting<Double> sweepArc;
   public final Setting<SweepPattern> sweepPattern;
   public final Setting<Double> chainDistance;
   public final Setting<Boolean> chainOneShot;
   public final Setting<AimCorrection> sweepCorrection;
   public final Setting<Boolean> diagnostics;
   public final Setting<Boolean> debugObserveManual;
   public final Setting<Double> range;
   public final Setting<Double> searchRange;
   public final Setting<Integer> scanHeight;
   public final Setting<Boolean> autoTool;
   public final Setting<Boolean> packetBreak;
   public final Setting<Boolean> multiBreak;
   public final Setting<Double> breakAimCone;
   public final Setting<Double> breakAimScreen;
   public final Setting<Double> chainMaxStroke;
   public final Setting<Boolean> crumbStop;
   public final Setting<Integer> fastBreakStandoff;
   public final Setting<Double> breakAimSettle;
   public final Setting<Boolean> noGrind;
   public final Setting<Double> localMassCone;
   public final Setting<Boolean> onlyPickaxe;
   public final Setting<Boolean> holdReset;
   public final Setting<Double> holdResetInterval;
   public final Setting<Boolean> useArea;
   public final Setting<BlockPos> pos1;
   public final Setting<BlockPos> pos2;
   public final Setting<Boolean> rotate;
   public final Setting<RotationMode> rotationMode;
   public final Setting<Double> rotationSpeed;
   public final Setting<Double> maxTurnSpeed;
   public final Setting<Double> minPitch;
   public final Setting<Double> maxPitch;
   public final Setting<Boolean> usePathfinder;
   public final Setting<Boolean> autoWalk;
   public final Setting<Boolean> allowSprint;
   public final Setting<Integer> sprintJumpDistance;
   public final Setting<Boolean> allowJump;
   public final Setting<Integer> maxDescentDepth;
   public final Setting<Integer> layerDwellTicks;
   public final Setting<Integer> descendLeftoverMax;
   public final Setting<Integer> walkBeforeDescend;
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
   public final Setting<ReactionOverride> failsafeRotationReaction;
   public final Setting<Boolean> failsafeTeleportCheck;
   public final Setting<ReactionOverride> failsafeTeleportReaction;
   public final Setting<Boolean> failsafeProximityCheck;
   public final Setting<ReactionOverride> failsafeProximityReaction;
   public final Setting<Boolean> failsafeIgnoreFriends;
   public final Setting<Boolean> failsafeWorldChangeCheck;
   public final Setting<ReactionOverride> failsafeWorldChangeReaction;
   public final Setting<Boolean> failsafeDesktopAlert;
   public final Setting<Boolean> failsafeServerScreenCheck;
   public final Setting<ReactionOverride> failsafeServerScreenReaction;
   public final Setting<Boolean> failsafeChatCheck;
   public final Setting<ReactionOverride> failsafeChatReaction;
   public final Setting<Boolean> failsafeMiningFatigueCheck;
   public final Setting<ReactionOverride> failsafeMiningFatigueReaction;
   public final Setting<List<String>> failsafeChatKeywordList;
   public final Setting<List<String>> failsafeCommands;
   private ChatKeywords compiledFailsafeKeywords;
   public final Setting<Boolean> render;
   public final Setting<Boolean> renderBlocksToMine;
   public final Setting<Boolean> renderCurrentTarget;
   public final Setting<Boolean> renderNextTarget;
   public final Setting<Boolean> renderArea;
   public final Setting<ShapeMode> shapeMode;
   public final Setting<Double> sessionLimitHours;
   public final Setting<List<String>> sessionEndCommands;
   public final NotifySettings notify;

   public MinerSettings(Settings settings) {
      this.compiledFailsafeKeywords = ChatKeywords.NONE;
      this.sgGeneral = settings.getDefaultGroup();
      this.sgArea = settings.createGroup("Mining Area");
      this.sgRotation = settings.createGroup("Rotation");
      this.sgPathfinder = settings.createGroup("Pathfinder");
      this.sgFilter = settings.createGroup("Block Filter");
      this.sgFailsafe = settings.createGroup("Failsafe");
      this.sgNotify = settings.createGroup("Notifications");
      this.sgRender = settings.createGroup("Render");
      this.sgSession = settings.createGroup("Session");
        mineMode = sgGeneral.add(new EnumSetting.Builder<MineMode>()
            .name("mine-mode")
            .description("Sweep = max throughput: the head glides across the mass at a constant speed with LMB held, breaking blocks as the crosshair crosses them (like a human sweeping) instead of aiming at each block one at a time — much faster in dense areas, but the least human-like. Hold = the plain fallback: pick one block, hold LMB on it until it breaks, then pick the next. Sweep is the default because it is the only mode that reaches the vanilla ceiling (~18-20 BPS against Hold's ~5-7).")
            .defaultValue(MineMode.Sweep)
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
        sweepArc = sgRotation.add(new DoubleSetting.Builder()
            .name("sweep-arc")
            .description("Sweep mode: HALF-width (degrees) of the working sector the head is allowed to sweep, measured from the frozen forward heading it faces when the pass starts. This is the anti-spin bound: at 80 the head reaches the blocks beside the body once the creep has buried it in the mass, so it whips ~160 degrees from wall to wall at sweep-speed — reads as spinning. 45 keeps the pass on the face in front; blocks that end up outside are still mined, by a single calm turn once the face is clear. Lower = calmer and more human, higher = fewer repositions.")
            .defaultValue(45.0)
            .min(15.0)
            .max(80.0)
            .sliderRange(20.0, 80.0)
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
        chainDistance = sgRotation.add(new DoubleSetting.Builder()
            .name("chain-distance")
            .description("Sweep mode: how far ONE link of the chain may reach, in blocks - not how long the chain gets. 1.5 takes a neighbour by face (1.0) or by edge (1.41), so the chain climbs a stepped face; a hole wider than this ends it, because past a hole the next block is a fresh pick rather than something the glide would cross anyway. Raised from 1.5 to 2.5 on 2026-08-20: at 1.5 a one-block hole (2.0) ended the chain, and `r` - the census letter for exactly this, no forward run within chain-distance - accounted for 503 of 1211 refusals with the chain answering only 30% of 1721 asks. After the change the chain answered 41% and `r` fell to 27% of refusals. Seven picks in ten were then a free flight rather than a run, and the windows that flew spent 97.7 degrees of head travel per block at 0.297 breaks a mining tick against 0.897 in the ones that swept.")
            .defaultValue(2.5)
            .min(1.0)
            .max(4.0)
            .sliderRange(1.0, 4.0)
            .visible(() -> mineMode.get() == MineMode.Sweep)
            .build()
        );
        chainOneShot = sgRotation.add(new BoolSetting.Builder()
            .name("chain-one-shot")
            .description("Sweep mode: the chain may only link blocks the tool takes in ONE hit. The chain is the glide-and-cross model made explicit - it names a run of blocks and flies the head through the whole polyline at sweep-speed, on the premise that vanilla takes each one down in the tick the crosshair is on it. Vanilla accumulates destroyProgress only while the crosshair stays on the SAME block, so a run flown across blocks the tool grinds pays one tick into each and throws all of them away, and does it again next tick because nothing broke and the same run is rebuilt from the same origin. Reported with no-grind off as the sweep pretending to one-shot blocks it cannot, moving the mouse hard and digging nothing, with Hold as the workaround. Off restores the pre-2026-08-22 chain, which is pure geometry and asks nothing about break time - worth alternating in-session on a mine whose one-shot rate swings, since that rate is the dominant term in this module and a between-session A/B cannot see past it. A slow block is still mined either way: with no run to fly the endpoint goes back to the tuned pass metric, which counts only crossable blocks in a corridor and therefore takes the NEAREST block on a slow face, and the aim commit holds it until it breaks.")
            .defaultValue(true)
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
            .build()
        );
        autoTool = sgGeneral.add(new BoolSetting.Builder()
            .name("auto-tool")
            .description("Swap to the hotbar slot that breaks the target fastest. Only ever BETWEEN breaks: vanilla compares the held stack when deciding whether a break is the same break, so a mid-break swap throws away the progress already paid for and puts an item-change packet inside a dig sequence. Supersedes only-pickaxe, which is a gate rather than a choice.")
            .defaultValue(false)
            .build()
        );
        packetBreak = sgGeneral.add(new BoolSetting.Builder()
            .name("packet-break")
            .description("Sweep only. Break the block the sweep CHOSE, by naming it, instead of waiting for the crosshair to glide onto it. Vanilla breaks only what the crosshair rests on, so throughput is capped by crosshair arrivals — measured at 0.39 blocks per mining tick against a ceiling of 1.0, with the missing 61% spent inside vanilla's post-break window, on air, on protected geometry, or in flight between blocks. Naming the block skips all four AND vanilla's five-tick post-break window, which startDestroyBlock does not read. Applies only to blocks the tool breaks in one hit; anything it grinds stays on the crosshair, because raising THAT cadence is what an anticheat's fast-break check is for. The head keeps gliding exactly as before, so this buys throughput without making the rotation any less human.")
            .defaultValue(false)
            .visible(() -> mineMode.get() == MineMode.Sweep)
            .build()
        );
        multiBreak = sgGeneral.add(new BoolSetting.Builder()
            .name("multi-break")
            .description("Needs packet-break. Let the named break share a tick with vanilla's, instead of standing down whenever the crosshair is going to take a block itself. That stand-down is the single largest refusal in the pb census — 1091 of 1604 mining ticks in a measured session — and every one of them is a tick with a second block available and nothing spending it. RISK, stated plainly: two blocks in one movement tick is what Grim's MultiBreak keys on. MultiBreak carries experimental = true, so a stock install neither alerts nor cancels on it, but a server CAN switch experimental checks on and some do — and there is no way for the client to find out which. Off unless you know the server. Total break rate stays under the server's own AntiNuker budget either way.")
            .defaultValue(false)
            .visible(() -> mineMode.get() == MineMode.Sweep && packetBreak.get())
            .build()
        );
        breakAimCone = sgGeneral.add(new DoubleSetting.Builder()
            .name("break-aim-cone")
            .description("How far off the crosshair packet-break may reach, in degrees. The named break takes the block the PASS chose, and without a bound it takes it wherever it is in range -- which is what makes blocks come off to the side of where the head is pointing. Measured 2026-08-23 with the gate off and break-aim-screen carrying it alone: named 5 off[<10:1 <25:0 <45:4 45+:0] look20%, four of five blocks 25 to 45 degrees off-axis. The screen gate cannot fix that on its own; at the default fov the screen is 51 degrees of horizontal half-width, so on-screen and under-the-crosshair are not the same requirement. 28 is the seat requirement stated directly: the head must be ON the block it is digging. It is deliberately no tighter, because PositionBreakPolicy refuses the crosshair block outright (sameAsVanillaTarget) -- a cone that only admitted blocks the head had ARRIVED at would refuse every named break there is and switch packet-break off in all but name. It costs throughput, knowingly, and 0 restores the old reach-anywhere behaviour.")
            .defaultValue(28.0)
            .min(0.0)
            .max(180.0)
            .sliderRange(0.0, 90.0)
            .visible(() -> mineMode.get() == MineMode.Sweep && packetBreak.get())
            .build()
        );

        breakAimScreen = sgGeneral.add(new DoubleSetting.Builder()
            .name("break-aim-screen")
            .description("How much of the SCREEN the named break may reach across, as a fraction. 1.0 is exactly the rendered viewport; 1.2 allows a fifth beyond its edge; 0 switches the gate off. This is the direct statement of the requirement that blocks must not come off where the head was not looking, and it is the right shape for it -- fov is the VERTICAL field of view, so at the default 70 and 16:9 the screen is about 35 degrees of vertical half-width against 51 horizontal, and no single cone radius describes that. break-aim-cone at 60 was letting 16% of named breaks land more than 45 degrees off-axis, well off the top of the screen; at 35 it was refusing blocks plainly visible to the side and cost 29% of the breaks per mining tick. Reads the live fov option and the real window aspect, so zooming and an ultrawide are both handled.")
            .defaultValue(1.0)
            .min(0.0).max(3.0).sliderRange(0.0, 2.0)
            .visible(() -> mineMode.get() == MineMode.Sweep && packetBreak.get())
            .build()
        );

        chainMaxStroke = sgRotation.add(new DoubleSetting.Builder()
            .name("chain-max-stroke")
            .description("Sweep mode: how far, in degrees off the current heading, the far end of a chain may sit. This was a hardcoded 50 and it is the DOMINANT chain refusal -- 1166 of 2858 measured, 41%: the chain finds a run of blocks and then discards it because the last link is past the ceiling. It was sized as an anti-spin limit for a PASS, which is a free flight across nothing, and it gates the CHAIN too, whose turn is productive work. Raising it costs nothing visually: the glide speed is governed by sweep-speed and max-turn-speed, so a longer stroke is a longer sweep and never a snap. Lower it if the head starts describing arcs that read as machine-planned rather than as working a face.")
            .defaultValue(90.0)
            .min(10.0).max(180.0).sliderRange(20.0, 180.0)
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

        fastBreakStandoff = sgGeneral.add(new IntSetting.Builder()
            .name("fast-break-standoff")
            .description("Milliseconds the named break withholds after each grind finishes. Grim's FastBreak has a START-keyed half, blockDelayBalance, which is ARMED in a stock install: below 275 ms between breaks the balance grows with no decay term, so it accumulates until it flags. 300 is what vanilla itself spends after a grind. The price is not fixed -- it scales with how often the tool GRINDS. On a mine the tool one-shots it cost 4.4% of mining ticks; on gravel with an iron shovel, where every block is a grind and a custom Haste enchantment one-shots only while it happens to be procced, it was measured at 0.241 refused named breaks per mining tick, refused precisely in the window after a grind where a Haste proc is most likely waiting. 0 switches it off -- worth trying with the server console open, since the client-side FastBreakWatch mirror is known to over-report and cannot settle this on its own.")
            .defaultValue(300)
            .min(0).max(600).sliderRange(0, 500)
            .visible(() -> mineMode.get() == MineMode.Sweep && packetBreak.get())
            .build()
        );
        breakAimSettle = sgGeneral.add(new DoubleSetting.Builder()
            .name("break-aim-settle")
            .description("Ticks of remaining head travel the named break will tolerate. The cone says WHETHER an off-axis block may be taken; this says whether taking it now would beat the crosshair to it -- a block that the head is not going to reach in time is a block that should not be dug at all. The rate is measured from how far the head moved last tick, not configured, because the mining glide is time-based and no setting states its speed. That measurement got sharper with SweepRetargetPolicy: a retarget now starts slow and ends slow, so a block picked at the FOOT of a stroke reads as far away in ticks and is refused, while the same block mid-stroke is not. A still head is not this gate's problem and stands it down; that is the cone's question, and asking it twice is just the expensive cone again. 2 pairs with a 28-degree cone: at the 220-310 deg/s the glide actually runs, two ticks is 22 to 31 degrees, so the two gates state one requirement rather than two. 0 = off.")

            .defaultValue(2.0)
            .min(0.0)
            .max(20.0)
            .sliderRange(0.0, 10.0)
            .visible(() -> mineMode.get() == MineMode.Sweep && packetBreak.get())
            .build()
        );
        noGrind = sgGeneral.add(new BoolSetting.Builder()
            .name("no-grind")
            .description("Never let vanilla accumulate a multi-tick break: release the attack key whenever the block under the crosshair is not one-shot with what is in hand. Every break then goes through startDestroyBlock, which sends a START and nothing else, so FINISHED_DIGGING is never sent and NEITHER half of Grim's FastBreak can be fed — a structural guarantee rather than a stand-off that has to be timed right. Why it is needed: continueDestroyBlock delegates to startDestroyBlock on every change of crosshair block, so a sweeping head emits a stream of STARTs, and Grim keeps ONE break context — startBreak and maximumBlockDamage are both overwritten by each one. Any finish is therefore timed against the newest START rather than its own, which is why the landing-edge fix left 7 flags and a peak balance of 1050 over 301 windows. THE COST IS REAL: this is a superset of the blanket airborne refusal that was removed for costing too much, since airborne blocks are exactly the ones that stop being one-shot (the fivefold penalty in getDestroySpeed). Measured on this mine at roughly 0.596 -> 0.499 breaks per mining tick, about -16%. On a mine whose blocks genuinely need grinding it refuses them outright, so the miner would sit on a face it will not break; the stuck watchdog is what has to catch that.")
            .defaultValue(true)
            .build()
        );
        localMassCone = sgGeneral.add(new DoubleSetting.Builder()
            .name("local-mass-cone")
            .description("How wide a group of blocks may be spread and still count as one MASS worth sweeping in place, in degrees. The decision \"mine here\" against \"walk somewhere denser\" used a plain count of reachable blocks, and a count cannot tell eight blocks in one face from eight scattered all round the body - the first is one continuous sweep, the second is eight separate targets with a full head swing between each. Measured 2026-08-20 at 17:08: cand~8.3 passed the threshold and held the module in place while deg/blk ran 265, 195 and 216 degrees of head travel PER BLOCK, with the aim census reading off51/off75/off137/off147/off152 - and 580 viable walk targets sitting unused in the same window. Measured between the candidates rather than from the head on purpose: the head sweeps, so a gate on the live head would flicker with the glide and answer a different question every tick. 0 = off, which restores the plain count.")
            .defaultValue(60.0)
            .min(0.0)
            .max(180.0)
            .sliderRange(0.0, 180.0)
            .build()
        );
        onlyPickaxe = sgGeneral.add(new BoolSetting.Builder()
            .name("only-pickaxe")
            .description("Only mine when holding a pickaxe.")
            .defaultValue(true)
            .visible(() -> !autoTool.get())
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
            .min(0.5)
            .max(10.0)
            .sliderRange(0.5, 10.0)
            .visible(() -> mineMode.get() == MineMode.Hold && holdReset.get())
            .build()
        );
        useArea = sgArea.add(new BoolSetting.Builder()
            .name("use-area")
            .description("Only mine blocks within the defined area.")
            .defaultValue(true)
            .build()
        );
      this.pos1 = (this.sgArea).add(((BlockPosSetting.Builder)((BlockPosSetting.Builder)((BlockPosSetting.Builder)((BlockPosSetting.Builder)(new BlockPosSetting.Builder()).name("pos-1")).description("First corner of the mining area.")).defaultValue(BlockPos.ZERO)).visible((this.useArea)::get)).build());
      this.pos2 = (this.sgArea).add(((BlockPosSetting.Builder)((BlockPosSetting.Builder)((BlockPosSetting.Builder)((BlockPosSetting.Builder)(new BlockPosSetting.Builder()).name("pos-2")).description("Second corner of the mining area.")).defaultValue(BlockPos.ZERO)).visible((this.useArea)::get)).build());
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
        rotationSpeed = sgRotation.add(new DoubleSetting.Builder()
            .name("rotation-speed")
            .description("Walking/returning turn speed (degrees per tick). Mining now uses the time-based transition below.")
            .defaultValue(25.0)
            .min(1.0)
            .max(180.0)
            .sliderRange(1.0, 180.0)
            .build()
        );
      DoubleSetting.Builder var27 = ((DoubleSetting.Builder)((DoubleSetting.Builder)(new DoubleSetting.Builder()).name("max-turn-speed")).description("Cap head-turn speed (degrees/second) for both mining AND walking/returning turns. Large or opposite turns are stretched to stay under it and start gently, so leaving a block to go to another target eases instead of snapping. 0 = no limit (old snap).")).defaultValue((double)320.0F).min((double)0.0F).max((double)1000.0F).sliderRange((double)60.0F, (double)600.0F);
      this.maxTurnSpeed = (this.sgRotation).add(((DoubleSetting.Builder)var27.visible((this.rotate)::get)).build());
      var27 = ((DoubleSetting.Builder)((DoubleSetting.Builder)(new DoubleSetting.Builder()).name("min-pitch")).description("Minimum pitch (looking up). Negative = looking up. -90 = straight up.")).defaultValue((double)-60.0F).min((double)-90.0F).max((double)0.0F).sliderRange((double)-90.0F, (double)0.0F);
      this.minPitch = (this.sgRotation).add(((DoubleSetting.Builder)var27.visible((this.rotate)::get)).build());
      var27 = ((DoubleSetting.Builder)((DoubleSetting.Builder)(new DoubleSetting.Builder()).name("max-pitch")).description("Maximum pitch (looking down). Positive = looking down. 90 = straight down.")).defaultValue((double)85.0F).min((double)0.0F).max((double)90.0F).sliderRange((double)0.0F, (double)90.0F);
      this.maxPitch = (this.sgRotation).add(((DoubleSetting.Builder)var27.visible((this.rotate)::get)).build());
        usePathfinder = sgPathfinder.add(new BoolSetting.Builder()
            .name("use-pathfinder")
            .description("Use pathfinder to walk to mining area. On by default: a reposition inside a mine is usually flat or one block up, and that case takes the direct fast-path rather than A* anyway, so what this actually buys is a route around the obstacle the fast-path cannot cross.")
            .defaultValue(true)
            .build()
        );
      BoolSetting.Builder var30 = (BoolSetting.Builder)((BoolSetting.Builder)((BoolSetting.Builder)(new BoolSetting.Builder()).name("auto-walk")).description("Automatically walk along the path.")).defaultValue(true);
      this.autoWalk = (this.sgPathfinder).add(((BoolSetting.Builder)var30.visible((this.usePathfinder)::get)).build());
        allowSprint = sgPathfinder.add(new BoolSetting.Builder()
            .name("allow-sprint")
            .description("Allow sprinting when walking to target.")
            .defaultValue(true)
            .visible(() -> usePathfinder.get() && autoWalk.get())
            .build()
        );
        sprintJumpDistance = sgPathfinder.add(new IntSetting.Builder()
            .name("sprint-jump-distance")
            .description("Hold jump while sprinting when the destination is FARTHER than this many blocks. Sprint-jumping is how a player actually crosses open ground, and the walker never did it: jump was wired only as a one-block climbing move, so a long trek and a one-block shuffle emitted the same keys. NOTE the scale: the block scan is a sphere of search-range (20 blocks by default), so nothing is ever farther than that and the walk goes to a stand SPOT a couple of blocks nearer still. 6 is about the outer third of a real trek. Raise search-range and this can rise with it. One landing in five is deliberately not jumped so the cadence is not a metronome. 0 = off; allow-sprint and allow-jump also both govern it, since a travel hop is a sprint and a jump.")
            .defaultValue(6)
            .min(0)
            .max(48)
            .sliderRange(0, 24)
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
        layerDwellTicks = sgPathfinder.add(new IntSetting.Builder()
            .name("layer-dwell-ticks")
            .description("How long (in ticks, 20 = 1s) the bot works a layer before dropping to the next, WHILE that layer still has reachable blocks left at or above your feet. max-descent-depth says how DEEP it may go and nothing said how FAST: with no brake the bot drills six layers in a second and strands itself at a worked-out bottom. Once the layer is spent within reach the dwell lifts at once and the bot digs down instead of trekking after the last scattered blocks - chasing crumbs is the slower answer and it is not what a player does. A short hard gap (12 ticks) between layers always applies, so the plunge stays impossible either way. 0 disables the brake. Sweep mode only.")
            .defaultValue(60)
            .min(0)
            .max(400)
            .sliderRange(0, 200)
            .visible(() -> feetBandGoverns())
            .build()
        );
        descendLeftoverMax = sgPathfinder.add(new IntSetting.Builder()
            .name("descend-leftover-max")
            .description("How many still-reachable blocks at or above your feet may be left before the bot gives up on them and digs down instead. This was a hardcoded 3 and it is the reason it dug down with blocks in arm's reach: three blocks you can already hit is not 'the layer is done'. 0 (default) means the reach has to be genuinely empty first, so the sides always win. Raise it to write off that many leftovers per layer - 3 restores the old behaviour. The layer dwell reads the same count, so its hold lifts exactly when descent wants to act. Sweep mode only.")
            .defaultValue(0)
            .min(0)
            .max(8)
            .sliderRange(0, 8)
            .visible(() -> feetBandGoverns())
            .build()
        );
        walkBeforeDescend = sgPathfinder.add(new IntSetting.Builder()
            .name("walk-before-descend")
            .description("Blocks. While a REAL mass (not a lone straggler) at or above your feet sits within this far, the bot walks over and mines it instead of taking the ground out from under itself. Without it the only thing that ever vetoed the floor was a mass inside ~2.7 blocks, so a face five blocks to the side was simply ignored and the bot sank. Mass BELOW the feet never holds the floor - that is what you descend into. A mass it cannot actually get to is written off by the walk exclusions within a few seconds and the hold lifts on its own. 0 disables it (old behaviour). Sweep mode only.")
            .defaultValue(8)
            .min(0)
            .max(16)
            .sliderRange(0, 16)
            .visible(() -> feetBandGoverns())
            .build()
        );
      var30 = (BoolSetting.Builder)((BoolSetting.Builder)((BoolSetting.Builder)(new BoolSetting.Builder()).name("use-sneak")).description("Hold sneak while mining (releases when jumping).")).defaultValue(false);
      this.useSneak = (this.sgPathfinder).add(((BoolSetting.Builder)var30.visible((this.usePathfinder)::get)).build());
      var30 = (BoolSetting.Builder)((BoolSetting.Builder)((BoolSetting.Builder)(new BoolSetting.Builder()).name("return-to-area")).description("Automatically return to mining area if player leaves it.")).defaultValue(true);
      this.returnToArea = (this.sgPathfinder).add(((BoolSetting.Builder)var30.visible((this.useArea)::get)).build());
      var30 = (BoolSetting.Builder)((BoolSetting.Builder)((BoolSetting.Builder)(new BoolSetting.Builder()).name("pause-mining-while-moving")).description("Don't mine while actively walking. Helps avoid anticheat detection.")).defaultValue(false);
      this.pauseMiningWhileMoving = (this.sgPathfinder).add(((BoolSetting.Builder)var30.visible((this.usePathfinder)::get)).build());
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
      var30 = (BoolSetting.Builder)((BoolSetting.Builder)((BoolSetting.Builder)(new BoolSetting.Builder()).name("allow-ladders")).description("Climb a ladder or vine beside the body instead of carving a step. It is the cheapest way up there is — nothing breaks, and vanilla lifts the body at 0.2 a tick for as long as something presses in — and it is the answer to the ascent reporting `arm`, which means the trigger fired and no column could be carved: 123 of 777 windows measured 2026-08-20, at a mean depth of 7 against a limit of 5 with the depth cap engaged in 97%. Off means the ascent only ever carves, which is the behaviour before 2026-08-20.")).defaultValue(true);
      this.allowLadders = (this.sgPathfinder).add(((BoolSetting.Builder)var30.visible((this.climbSteps)::get)).build());
      var30 = (BoolSetting.Builder)((BoolSetting.Builder)((BoolSetting.Builder)(new BoolSetting.Builder()).name("render-path")).description("Render the calculated path.")).defaultValue(true);
      this.renderPath = (this.sgPathfinder).add(((BoolSetting.Builder)var30.visible((this.usePathfinder)::get)).build());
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
      EnumSetting.Builder var36 = (EnumSetting.Builder)((EnumSetting.Builder)((EnumSetting.Builder)(new EnumSetting.Builder()).name("failsafe-reaction")).description("What the whole group does by default. Pause: drop everything for the hold below, then carry on by itself. Disable: switch the module off. AlertOnly: report and keep mining — use it to tune the thresholds against a live server before trusting the reaction. Every check below carries its own reaction row that can override this one; they all start on Default, which is this.")).defaultValue(FailsafeReaction.Pause);
      this.failsafeReaction = (this.sgFailsafe).add(((EnumSetting.Builder)var36.visible((this.failsafe)::get)).build());
      BoolSetting.Builder var37 = (BoolSetting.Builder)((BoolSetting.Builder)((BoolSetting.Builder)(new BoolSetting.Builder()).name("failsafe-rotation")).description("Trip when a server-forced rotation is still in effect after the confirmation window. The classic staff probe.")).defaultValue(true);
      this.failsafeRotationCheck = (this.sgFailsafe).add(((BoolSetting.Builder)var37.visible((this.failsafe)::get)).build());
        failsafeRotationReaction = sgFailsafe.add(new EnumSetting.Builder<ReactionOverride>()
            .name("failsafe-rotation-reaction")
            .description("What THIS check does when it trips, overriding failsafe-reaction above. Default follows the group setting.")
            .defaultValue(ReactionOverride.Default)
            .visible(() -> failsafe.get() && failsafeRotationCheck.get())
            .build()
        );
      var37 = (BoolSetting.Builder)((BoolSetting.Builder)((BoolSetting.Builder)(new BoolSetting.Builder()).name("failsafe-teleport")).description("Trip when the server moves you WITHIN THE SAME WORLD and you are still displaced afterwards. A move to another world is handled by failsafe-world-change instead, because coordinates in two worlds cannot be compared. Two distances apply: a teleport that leaves you inside your mining area has to be a long one (a mine that resets by teleporting you must not read as an intervention), while one that throws you out of the area counts at a much shorter distance. \"Inside the area\" is tested horizontally only (X/Z) — the reset's vertical lift is never treated as leaving, but a staff /tp that moves you sideways is.")).defaultValue(true);
      this.failsafeTeleportCheck = (this.sgFailsafe).add(((BoolSetting.Builder)var37.visible((this.failsafe)::get)).build());
        failsafeTeleportReaction = sgFailsafe.add(new EnumSetting.Builder<ReactionOverride>()
            .name("failsafe-teleport-reaction")
            .description("What THIS check does when it trips, overriding failsafe-reaction above. Default follows the group setting.")
            .defaultValue(ReactionOverride.Default)
            .visible(() -> failsafe.get() && failsafeTeleportCheck.get())
            .build()
        );
      var37 = (BoolSetting.Builder)((BoolSetting.Builder)((BoolSetting.Builder)(new BoolSetting.Builder()).name("failsafe-player-nearby")).description("Trip when another player has stood close for the hold time. OFF by default: on a shared public mine somebody is always nearby, and pausing every few minutes is a pattern of its own.")).defaultValue(false);
      this.failsafeProximityCheck = (this.sgFailsafe).add(((BoolSetting.Builder)var37.visible((this.failsafe)::get)).build());
        failsafeProximityReaction = sgFailsafe.add(new EnumSetting.Builder<ReactionOverride>()
            .name("failsafe-player-nearby-reaction")
            .description("What THIS check does when it trips, overriding failsafe-reaction above. The one most worth pinning down: somebody walking past is the mildest thing this layer detects, and on a shared mine it is also the most frequent, so a Pause here where the rest of the group is set to Disable keeps the session alive.")
            .defaultValue(ReactionOverride.Default)
            .visible(() -> failsafe.get() && failsafeProximityCheck.get())
            .build()
        );
        failsafeIgnoreFriends = sgFailsafe.add(new BoolSetting.Builder()
            .name("failsafe-ignore-friends")
            .description("Do not count players on your Meteor friends list toward failsafe-player-nearby. The detector exists to catch somebody watching, and a friend standing in a shared mine is the one nearby player who is not that. Note that Meteor matches a friend by NAME, not by UUID: on a server with nick or disguise plugins a stranger wearing a friend's name inherits the exemption, so turn this off there.")
            .defaultValue(true)
            .visible(() -> failsafe.get() && failsafeProximityCheck.get())
            .build()
        );
      var37 = (BoolSetting.Builder)((BoolSetting.Builder)((BoolSetting.Builder)(new BoolSetting.Builder()).name("failsafe-world-change")).description("Trip when the world under you changes — a warp to another world of the same server, a dimension change, a proxy hop to another backend, a full rejoin. This is also what catches a teleport ACROSS worlds; the teleport check above only sees moves inside one.")).defaultValue(true);
      this.failsafeWorldChangeCheck = (this.sgFailsafe).add(((BoolSetting.Builder)var37.visible((this.failsafe)::get)).build());
        failsafeWorldChangeReaction = sgFailsafe.add(new EnumSetting.Builder<ReactionOverride>()
            .name("failsafe-world-change-reaction")
            .description("What THIS check does when it trips, overriding failsafe-reaction above. Worth pinning UP rather than down: at the far end of a warp there is nothing to mine and a pause just stands there swinging at air, so Disable is usually the honest answer even when the rest of the group pauses.")
            .defaultValue(ReactionOverride.Default)
            .visible(() -> failsafe.get() && failsafeWorldChangeCheck.get())
            .build()
        );
      var37 = (BoolSetting.Builder)((BoolSetting.Builder)((BoolSetting.Builder)(new BoolSetting.Builder()).name("failsafe-desktop-alert")).description("Pop a native OS notification with a sound when a failsafe trips — macOS Notification Center, Windows toast. Fires whatever the reaction is, and independently of the Discord notifications, so it works with no bot configured. This is the one that reaches you when the game is minimised, which is why it is on: it costs nothing when nothing trips, and a tripped failsafe nobody sees is a session spent paused.")).defaultValue(true);
      this.failsafeDesktopAlert = (this.sgFailsafe).add(((BoolSetting.Builder)var37.visible((this.failsafe)::get)).build());
      var37 = (BoolSetting.Builder)((BoolSetting.Builder)((BoolSetting.Builder)(new BoolSetting.Builder()).name("failsafe-server-screen")).description("Trip when the SERVER opens a container on you — a captcha, a check panel, a verify menu. Your own inventory sends no such packet, so this only ever fires on something somebody opened.")).defaultValue(true);
      this.failsafeServerScreenCheck = (this.sgFailsafe).add(((BoolSetting.Builder)var37.visible((this.failsafe)::get)).build());
        failsafeServerScreenReaction = sgFailsafe.add(new EnumSetting.Builder<ReactionOverride>()
            .name("failsafe-server-screen-reaction")
            .description("What THIS check does when it trips, overriding failsafe-reaction above. A captcha has a deadline: whatever this does, it does not answer the menu, so Disable is the safer pin.")
            .defaultValue(ReactionOverride.Default)
            .visible(() -> failsafe.get() && failsafeServerScreenCheck.get())
            .build()
        );
      var37 = (BoolSetting.Builder)((BoolSetting.Builder)((BoolSetting.Builder)(new BoolSetting.Builder()).name("failsafe-chat")).description("Trip when a chat line names you, or matches one of the keywords below. On a live server this is the FIRST thing that happens — somebody types your name long before anybody turns your head, so it is on by default. The false positives are server-specific: an auto-sell plugin broadcasting your name every minute would otherwise wedge the module, and the trigger disarms itself for the session and says so when it sees that. Keep the keyword list below narrow, or turn this off outright on a server that shouts your name.")).defaultValue(true);
      this.failsafeChatCheck = (this.sgFailsafe).add(((BoolSetting.Builder)var37.visible((this.failsafe)::get)).build());
        failsafeChatReaction = sgFailsafe.add(new EnumSetting.Builder<ReactionOverride>()
            .name("failsafe-chat-reaction")
            .description("What THIS check does when it trips, overriding failsafe-reaction above. The loosest detector in the group and the one with server-specific false positives, so AlertOnly here is how you keep it armed while you find out what your server actually shouts.")
            .defaultValue(ReactionOverride.Default)
            .visible(() -> failsafe.get() && failsafeChatCheck.get())
            .build()
        );
        failsafeChatKeywordList = sgFailsafe.add(new StringListSetting.Builder()
            .name("failsafe-chat-keywords")
            .description("Extra triggers for the check above, each a Java regular expression matched anywhere in a line, ignoring case. Your own name always counts and does not need listing. Keep these NARROW — this list stops the module, unlike the notify list which only sends a message.")
            .defaultValue(List.of())
            .visible(() -> failsafe.get() && failsafeChatCheck.get())
            .build()
        );
      var37 = (BoolSetting.Builder)((BoolSetting.Builder)((BoolSetting.Builder)(new BoolSetting.Builder()).name("failsafe-mining-fatigue")).description("Trip while Mining Fatigue is on you. Nothing in a mine of one-hit blocks applies it by accident, so it arrived because somebody sent it — and it is the cheapest anti-macro probe a server has, because a player notices instantly while a macro keeps swinging at the same cadence into blocks that no longer break. It also invalidates every break time the module has computed: the debuff is folded into the vanilla break speed, so a client finishing breaks on its old schedule is claiming a speed the server can prove it did not have. Any level counts — Fatigue I is already enough to turn a one-hit block into a multi-tick one. While the reaction is a Pause that expires with the effect still on you, it simply trips again, and the usual escalation decides when repeats have gone on long enough.")).defaultValue(true);
      this.failsafeMiningFatigueCheck = (this.sgFailsafe).add(((BoolSetting.Builder)var37.visible((this.failsafe)::get)).build());
        failsafeMiningFatigueReaction = sgFailsafe.add(new EnumSetting.Builder<ReactionOverride>()
            .name("failsafe-mining-fatigue-reaction")
            .description("What THIS check does when it trips, overriding failsafe-reaction above. The effect outlasts any pause by minutes, so a Pause here buys a cycle of trip-pause-resume until escalation stops the session; pin it to Disable to skip straight to that.")
            .defaultValue(ReactionOverride.Default)
            .visible(() -> failsafe.get() && failsafeMiningFatigueCheck.get())
            .build()
        );
      StringListSetting.Builder var45 = (StringListSetting.Builder)((StringListSetting.Builder)((StringListSetting.Builder)(new StringListSetting.Builder()).name("failsafe-commands")).description("What to type when a failsafe trips, one line per second. A line starting with / is a server command, a line starting with . is a Meteor command (.disconnect, .toggle <module>), anything else is said in chat. Runs on a Pause and on a Disable, but NOT on AlertOnly - that mode exists to watch the thresholds without the module doing anything. A Disable waits for the whole list before switching off, so a .disconnect placed first means the lines after it are never typed. One list per episode: a trip that lands while the failsafe still holds control from the one that armed the list - including a repeat trip from someone still standing there - does not retype it; a Disable still switches the module off. Once control is released and mining resumes, the next trip runs the list again.")).defaultValue(List.of());
      this.failsafeCommands = (this.sgFailsafe).add(((StringListSetting.Builder)var45.visible((this.failsafe)::get)).build());
        render = sgRender.add(new BoolSetting.Builder()
            .name("render")
            .description("Render the block being mined and area.")
            .defaultValue(true)
            .build()
        );
      BoolSetting.Builder var46 = (BoolSetting.Builder)((BoolSetting.Builder)((BoolSetting.Builder)(new BoolSetting.Builder()).name("render-blocks-to-mine")).description("Render all blocks in the mining list.")).defaultValue(false);
      this.renderBlocksToMine = (this.sgRender).add(((BoolSetting.Builder)var46.visible((this.render)::get)).build());
      var46 = (BoolSetting.Builder)((BoolSetting.Builder)((BoolSetting.Builder)(new BoolSetting.Builder()).name("render-current-target")).description("Render the block currently being mined.")).defaultValue(true);
      this.renderCurrentTarget = (this.sgRender).add(((BoolSetting.Builder)var46.visible((this.render)::get)).build());
      var46 = (BoolSetting.Builder)((BoolSetting.Builder)((BoolSetting.Builder)(new BoolSetting.Builder()).name("render-next-target")).description("Render the next block to walk to when no reachable blocks nearby.")).defaultValue(true);
      this.renderNextTarget = (this.sgRender).add(((BoolSetting.Builder)var46.visible((this.render)::get)).build());
        renderArea = sgRender.add(new BoolSetting.Builder()
            .name("render-area")
            .description("Render the mining area.")
            .defaultValue(true)
            .visible(() -> render.get() && useArea.get())
            .build()
        );
      EnumSetting.Builder var49 = (EnumSetting.Builder)((EnumSetting.Builder)((EnumSetting.Builder)(new EnumSetting.Builder()).name("shape-mode")).description("How the shapes are rendered.")).defaultValue(ShapeMode.Both);
      this.shapeMode = (this.sgRender).add(((EnumSetting.Builder)var49.visible((this.render)::get)).build());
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
      this.notify = new NotifySettings(this.sgNotify);
   }

   public double nearMassGate() {
      return Math.max((double)2.5F, (Double)this.range.get() * 0.6);
   }

   public boolean feetBandGoverns() {
      return this.mineMode.get() == MineMode.Sweep;
   }

   public ChatKeywords failsafeChatKeywords() {
      this.compiledFailsafeKeywords = this.compiledFailsafeKeywords.updatedFor((List)this.failsafeChatKeywordList.get());
      return this.compiledFailsafeKeywords;
   }

   /** True while the miner owns the outgoing rotation instead of the player's. */
   public boolean silent() {
      return rotate.get() && rotationMode.get() == RotationMode.Silent;
   }
}
