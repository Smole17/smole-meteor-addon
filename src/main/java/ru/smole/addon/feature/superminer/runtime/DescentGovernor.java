package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import ru.smole.addon.feature.superminer.BlockReachPolicy;
import ru.smole.addon.feature.superminer.*;

import java.util.function.BooleanSupplier;

/**
 * How far down, and how fast.
 *
 * <p>Four brakes sit on the floor, and they exist because each was a separate
 * reported failure:
 *
 * <ul>
 *   <li><b>The depth cap</b> bounds how DEEP descent may go below the top of the
 *       mine, so free-Sweep strip-mines the top band and lets the mine's reset
 *       teleport it back up instead of boring to a worked-out bottom at ~1 BPS.
 *   <li><b>The layer dwell</b> bounds how FAST. The cap said nothing about rate:
 *       when the band around the miner ran out, the cap yielded and with no
 *       brake behind it the bot drilled six layers in a second and stranded
 *       itself under all the remaining mass.
 *   <li><b>The descent commitment</b> holds a taken decision across the
 *       break-and-fall window. Without it the descent cancels itself after
 *       exactly one block, because the column is re-read at the LIVE feet every
 *       tick and depth one is air while the body is still falling into it.
 *   <li><b>A committed carve</b> shuts the floor outright while the three cells of a climb are
 *       being cut. It is the only brake here that is not about descending at all: the body stands
 *       still on the old layer for that whole window, and the permission below hands out the
 *       floor freely with no near walk target — so the take-off platform is exactly what would
 *       get mined away. The landing needs no help from here: the layer dwell restarts on the
 *       feet-Y change the hop itself causes.
 * </ul>
 *
 * <p><b>Every floor permission is combined in {@link #floorAllowed} and nowhere
 * else.</b> It used to be spelled out again at each selector as
 * {@code descendNow() || topDownAllows}, and the depth cap — added later, to
 * descendNow only — slipped straight through those copies and was inert for
 * three weeks. Do not re-scatter it.
 */
public final class DescentGovernor {

    // Sweep "layer done -> descend" trigger (see LayerDescentPolicy). Once the
    // reachable at-or-above-feet blocks in range have thinned to at most
    // `descend-leftover-max` while at least DESCEND_FLOOR_SOLID_MIN mineable
    // blocks sit in the column underfoot, abandon the scattered crumbs of this
    // layer and dig straight down instead of trekking across the layer picking
    // them off one by one.
    //
    // This was a hardcoded 3 until 2026-08-16 and that constant IS the reported
    // «копает вниз, хотя блоки в упор рядом»: once it holds, TargetSelector culls
    // every at-or-above candidate past the near gate AND tickSweepMining's
    // OWN-COLUMN DIG sits at the top of the aim chain, so three blocks in arm's
    // reach were not merely deprioritised, they were unreachable by the sweep.
    // The operator now sizes the write-off; 0 means the reach must be empty.
    // Contiguity in the column underfoot IS the safety guarantee: every block mined drops
    // the player onto the next solid one, so a descent can never breach a thin crust over
    // a cave, a void or lava. Three is the shallowest depth that still keeps two solid
    // blocks beneath the one being broken, and the check re-runs at the live feet
    // position every tick, so the buffer is re-established before each further step.
    //
    // Package-visible because BlockScanner's free-Sweep band must reach at least this far
    // below the feet: the floor probe below tests scanner.contains(), so a shallower band
    // would report floorMass 0 for a solid column and silently disable descent entirely.
    static final int DESCEND_FLOOR_SOLID_MIN = 3;
    /**
     * Ticks a decision to descend stays committed once taken.
     *
     * <p>Without it the descent cancels itself after exactly one block.
     * computeDescendNow re-reads the column at the LIVE feet position every tick, so
     * between the moment the floor block breaks and the moment the body has actually
     * fallen into the hole, depth one is air, the floor mass reads zero, the far upper
     * crumbs are re-admitted to the candidate pool and the miner turns straight back to
     * trekking after the leftovers it had just decided to abandon. That is the reported
     * behaviour. The commitment covers the break-and-fall window; it is dropped the
     * moment the feet actually move down, so a genuine re-evaluation happens at every
     * new layer.
     */
    private static final int DESCEND_COMMIT_TICKS = 30;

    private final Minecraft mc = Minecraft.getInstance();
    private final MinerSettings cfg;
    private final BlockScanner scanner;
    /** Whether the miner is actually MINING right now — see {@link #descendNow}. */
    private final BooleanSupplier mining;
    /**
     * Whether a step-ascent carve is committed right now — see {@code AscentGovernor}.
     *
     * <p>Injected rather than passed to {@link #floorAllowed} as a parameter. Every call site
     * would compute the identical value, and a parameter every caller derives the same way is a
     * parameter that eventually gets derived wrong somewhere; this class's standing rule is that
     * floor permissions are combined in one place. Defaults to "no ascent", so an unbound governor
     * behaves exactly as it did before this existed.
     */
    private BooleanSupplier ascending = () -> false;
    /**
     * Whether a mass worth walking to is holding the floor shut — see {@code TargetSelector
     * #walkMassHoldsFloor} and {@link DigDownPolicy#walkMassHolds}.
     *
     * <p>Injected for the same reason {@link #ascending} is, and from the same place: the walk
     * target and its viability live in the selector, which is constructed after this. Defaults
     * to "nothing holding", so an unbound governor behaves exactly as it did before this
     * existed — which is also what the tests rely on.
     */
    private BooleanSupplier walkHolding = () -> false;

    // Free-Sweep descent depth cap: the top of the current mine = the highest
    // feet-Y seen this cycle. A mine reset teleports the player to the top, which
    // raises feet-Y, so this re-anchors to the mine top automatically (free-Sweep
    // has no reset event).
    private int cycleTopY = Integer.MIN_VALUE;

    // Layer dwell: age of the current layer, and the feet Y it is aged against.
    private int dwellFeetY = Integer.MIN_VALUE;
    private int layerAgeTicks = 0;

    // Remaining ticks of the descent commitment, and the feet Y it was taken at.
    private int commitTicks = 0;
    private int commitFeetY = Integer.MIN_VALUE;

    /** Set by {@link #onRelocated}, held until the body is back on the ground. See
     *  there for why a server teleport must not be charged the dwell. */
    private boolean relocationSettling = false;

    // Per-tick memos: every floor decision of the tick asks these, and massAbove
    // walks the whole scan set.
    private boolean descendNowTick = false, descendNowValid = false;
    private boolean cappedTick = false, cappedValid = false;
    private boolean dwellingTick = false, dwellingValid = false;
    private int upperReachableTick = 0;
    private boolean upperReachableValid = false;

    public DescentGovernor(MinerSettings cfg, BlockScanner scanner, BooleanSupplier mining) {
        this.cfg = cfg;
        this.scanner = scanner;
        this.mining = mining;
    }

    /**
     * Wire the ascent in. Called once by {@code SuperMiner}, which cannot do it in a field
     * initialiser because this governor is constructed first — the ascent needs it.
     */
    public void bindAscent(BooleanSupplier ascending) {
        this.ascending = ascending;
    }

    /**
     * Wire the walk hold in. Same call site and same reason as {@link #bindAscent}: the
     * selector that owns the walk target is constructed after this governor, which it reads.
     *
     * <p>No cycle: the supplier resolves to {@code TargetSelector#findWalkTarget}, which is
     * memoized per tick and whose scan touches neither this class nor the ascent.
     */
    public void bindWalkHold(BooleanSupplier walkHolding) {
        this.walkHolding = walkHolding;
    }

    /** The {@code walk-before-descend} veto for this tick. Cheap — the walk target behind it
     *  is memoized per tick by the selector — so it is read rather than memoized again. */
    public boolean walkHeld() {
        return walkHolding.getAsBoolean();
    }

    /** The operator's write-off allowance: how many reachable at-or-above-feet blocks may
     *  remain and still count as "this layer is done". Read in three places (the trigger, the
     *  dwell's release and {@link #upperReachable()}'s saturation cap) and they must agree, or
     *  the brake stops releasing exactly when the trigger wants to fire. */
    private int leftoverMax() {
        return cfg.descendLeftoverMax.get();
    }

    public void reset(int feetY) {
        descendNowValid = cappedValid = dwellingValid = upperReachableValid = false;
        commitTicks = 0;
        commitFeetY = Integer.MIN_VALUE;
        cycleTopY = feetY;
        // Serve a full dwell on the layer we activate on rather than plunging off it.
        dwellFeetY = cycleTopY;
        layerAgeTicks = 0;
        relocationSettling = false;
    }

    /**
     * The server moved the body somewhere else — on the operator's mine that means
     * the reset just lifted it onto the roof of a freshly regenerated mine.
     *
     * <p>Two things have to happen at once, and neither used to.
     *
     * <p><b>The new mine top is here.</b> {@link #tick} does raise {@code cycleTopY}
     * with the player, so the cap re-anchored on its own — but only after the fall
     * settled, and it kept the descent commitment taken tens of blocks below.
     *
     * <p><b>The dwell must not be charged for the move.</b> This is the part that
     * cost the reported two seconds. {@link LayerDwellPolicy#track} restarts the
     * layer clock on <em>any</em> change of feet Y, and a teleport is the largest
     * change of feet Y there is — so the reset itself armed
     * {@link LayerDwellPolicy#BURST_GAP_TICKS} of unconditional floor refusal. On a
     * mine roof every candidate is below the feet, so a shut floor is an empty
     * candidate pool: the machine went IDLE and stood perfectly still, head and all,
     * until the gap ran out. The brake exists to stop the miner drilling six layers
     * of its own accord in one second; a server teleport is not that, and the depth
     * cap still bounds where this lands. So the layer arrives already served, and
     * the next layer change — a self-driven one — is charged normally again.
     *
     * <p>The exemption is held until the body lands rather than consumed on the
     * spot: a teleport that drops the player the last few blocks changes feet Y on
     * every falling tick, and each one would re-arm the gap we just cleared.
     */
    public void onRelocated(int feetY) {
        descendNowValid = cappedValid = dwellingValid = upperReachableValid = false;
        commitTicks = 0;
        commitFeetY = feetY;
        cycleTopY = feetY;
        dwellFeetY = feetY;
        layerAgeTicks = servedDwell();
        relocationSettling = true;
    }

    /** A dwell age that reads as "this layer has had its time" for both halves of
     *  {@link LayerDwellPolicy#held} — the hard gap and the configured dwell. */
    private int servedDwell() {
        return Math.max(cfg.layerDwellTicks.get(), LayerDwellPolicy.BURST_GAP_TICKS);
    }

    /** Age the layer, track the mine top, and expire the commitment. Must run
     *  before any decision reads them. */
    public void tick() {
        descendNowValid = cappedValid = dwellingValid = upperReachableValid = false;
        if (mc.player == null) return;

        int feetY = mc.player.blockPosition().getY();

        // Expire the descent commitment: one tick per tick, and immediately once the
        // feet have actually changed layer — a completed step deserves a fresh decision.
        if (feetY != commitFeetY) {
            commitFeetY = feetY;
            commitTicks = 0;
        } else if (commitTicks > 0) {
            commitTicks--;
        }

        // Age the current layer BEFORE any decision reads it, so a tick that just
        // changed layer sees age 0 and holds the floor immediately. While a
        // relocation is still settling the layer keeps its served age instead — see
        // onRelocated for why the teleport must not pay the dwell it caused.
        // Sampled before the landing check below can clear it, so the tick the body
        // lands is still handled as part of the relocation — that tick is precisely
        // the one that knows where the new mine top is.
        boolean settling = relocationSettling;
        if (settling) {
            layerAgeTicks = Math.max(layerAgeTicks, servedDwell());
            dwellFeetY = feetY;
            if (mc.player.onGround()) relocationSettling = false;
        } else {
            layerAgeTicks = LayerDwellPolicy.track(feetY, dwellFeetY, layerAgeTicks);
            dwellFeetY = feetY;
        }

        if (settling || cycleTopY == Integer.MIN_VALUE) {
            // Anchor the band on where the teleport actually leaves us, not on the
            // air it dropped us through: the roof we land on is the new mine top.
            cycleTopY = feetY;
        } else {
            // The top rises with the player, and — once the feet are a full band's
            // worth BELOW the band — slides down to meet them. Without the slide the
            // cap is a one-way ratchet: its own starvation valve can drop the miner
            // under the band, mass then exists above the cap again, and the floor
            // stays locked at a worked-out bottom with no ascent to climb back (both
            // are tombstoned). See DescentDepthPolicy#trackTop. Only free-Sweep is
            // governed by the cap, so only free-Sweep re-bases.
            int slideDepth = capGoverns() ? cfg.maxDescentDepth.get() : 0;
            cycleTopY = DescentDepthPolicy.trackTop(feetY, cycleTopY, slideDepth);
        }
    }

    // ------------------------------------------------------------- readouts

    public int cycleTopY() {
        return cycleTopY;
    }

    public int layerAgeTicks() {
        return layerAgeTicks;
    }

    /**
     * Whether the cap and the dwell govern this tick.
     *
     * <p>Read from {@code MinerSettings#feetBandGoverns} so this, the scan band and the
     * diag token can never disagree. It used to read {@code Sweep && !useArea}, on the
     * grounds that area mode had vertical control of its own in the scanner's layer
     * bounds — it did, but only with layer mining on, and {@code useArea} alone was left
     * with no vertical control at all, which is the "bores straight to the bottom of the
     * box" report. Layer mining is gone; the feet band is now the only regime, and area
     * mode is no longer exempt from anything.
     */
    private boolean capGoverns() {
        return cfg.feetBandGoverns();
    }

    // --------------------------------------------------------- floor permission

    /**
     * Whether floor blocks (below the feet) may be mined right now — a far
     * elevated walk target is not a reason to refuse the floor underfoot.
     *
     * <p>The single combination point for all three brakes plus the top-down
     * rule. @see DigDownPolicy @see DescentDepthPolicy#floorAllowed
     */
    public boolean floorAllowed(BlockPos walkTarget) {
        if (mc.player == null) return true;
        // A committed carve outranks every floor permission below. While the three cells are
        // being cut the body stands still on the old layer, and DigDownPolicy hands the floor
        // out freely whenever no near at-or-above walk target exists — so without this the aim
        // chain can nominate the block under the body's own feet and dig the take-off platform
        // away while the landing is still being opened. The step ahead is protected elsewhere
        // (stepRefuses); this protects the ground the jump leaves from.
        if (ascending.getAsBoolean()) return false;
        double gate = cfg.nearMassGate();
        double distSq = walkTarget == null ? 0.0
            : mc.player.getEyePosition().distanceToSqr(Vec3.atCenterOf(walkTarget));
        boolean topDownAllows = DigDownPolicy.allowed(
            mc.player.blockPosition().getY(),
            walkTarget != null,
            walkTarget == null ? 0 : walkTarget.getY(),
            distSq,
            gate * gate);
        return DescentDepthPolicy.floorAllowed(
            capped(), dwelling(), walkHeld(), descendNow(), topDownAllows);
    }

    // ------------------------------------------------------------- descend now

    /**
     * Sweep "layer done -> descend" decision, memoized per tick. Once the
     * reachable at-or-above-feet blocks in range have thinned to a scatter while
     * a solid floor mass sits underfoot, the block selectors drop the far upper
     * crumbs so the miner digs straight down instead of trekking the layer
     * picking them off.
     */
    public boolean descendNow() {
        if (descendNowValid) return descendNowTick;
        descendNowValid = true;
        // The cap outranks the break-and-fall commitment too: one armed a layer
        // above the cap must not carry the body on through it. The layer dwell is
        // the same kind of authority, and it has to reach the DECISION and not only
        // the floor permission: the sweep's own-column branch outranks every other
        // aim once descendNow() holds, so leaving the decision standing would drive
        // the head straight down at a floor the gate below then refuses — aiming at
        // a block it will not break, which is the 0-BPS pan.
        // The walk hold is the same tier of authority for the same reason: it is not enough
        // for it to shut the floor, because the OWN-COLUMN DIG branch of the aim chain reads
        // this decision and nothing else — leaving it standing would park the head on a
        // block the gate below then refuses, which is the 0-BPS pan. Clearing the commitment
        // matters too: a mass that comes into range mid-fall must not be ignored for the
        // remaining commitment window.
        if (capped() || dwelling() || walkHeld()) {
            commitTicks = 0;
            return descendNowTick = false;
        }
        if (computeDescendNow()) {
            // Only ARM the commitment while actually mining. This is a memoized getter
            // with a side effect and it is called from the IDLE and WALKING decision
            // paths too; arming it from there would keep the far-crumb cull switched on
            // for a second and a half of walking, narrowing the aim pool somewhere the
            // decision was never going to be acted on. The window it exists to cover —
            // a floor block breaking and the body falling into the hole — only happens
            // in MINING.
            if (mining.getAsBoolean()) commitTicks = DESCEND_COMMIT_TICKS;
            descendNowTick = true;
        } else {
            // Hold the decision across the break-and-fall window — see
            // DESCEND_COMMIT_TICKS for why re-deciding there sends the miner back to
            // trekking after the crumbs it just abandoned.
            descendNowTick = commitTicks > 0;
        }
        return descendNowTick;
    }

    /**
     * How many still-mineable, reachable, in-list blocks sit at or above the feet —
     * saturating at {@link #leftoverMax()}{@code + 1}, since every caller only compares
     * it against that threshold and a full layer would otherwise cost a reach check per
     * block. Memoized for the tick: two brakes and the descend trigger all ask it.
     *
     * <p>Reachability is the whole point of the measurement. A wider "workable a short
     * reposition away" count was tried (2026-07-09, descend-nearby-radius/max) and had to
     * be reverted: it counted surface-exposed at/above-feet blocks over {@code range * 2}
     * with NO reach/LOS gate, which in a solid area box is ALWAYS over the threshold, so
     * descent could never fire and the miner ground the top of the box forever. Occluded
     * and behind-a-wall blocks are not this layer's work, and counting them is what turns
     * a brake into a lock.
     */
    /**
     * Read-only view of the trigger's own input, for the diagnostics line.
     *
     * <p>Exposed because the descent decision was argued about from the outside for a whole
     * session without it. The count is what {@code descendNow} actually tests against
     * {@code descend-leftover-max}; the wider "is there mass at this level at all" question is
     * a DIFFERENT number and is sampled separately, deliberately — a wide, ungated count was
     * tried as a decision input on 2026-07-09 and had to be reverted, because in a solid area
     * box it is always over any threshold and descent could then never fire.
     */
    public int upperReachableCount() {
        return upperReachable();
    }

    private int upperReachable() {
        if (upperReachableValid) return upperReachableTick;
        upperReachableValid = true;
        upperReachableTick = computeUpperReachable();
        return upperReachableTick;
    }

    private int computeUpperReachable() {
        if (mc.player == null || mc.level == null || scanner.isEmpty()) return 0;
        Vec3 eyePos = mc.player.getEyePosition();
        BlockPos playerPos = mc.player.blockPosition();
        double rangeSq = cfg.range.get() * cfg.range.get();

        int cap = leftoverMax();
        int n = 0;
        for (BlockPos pos : scanner.blocks) {
            if (pos.getY() < playerPos.getY()) continue;
            // Nearest point of the block, not its centre -- the same correction the selector's
            // gates got. This count is what descendNow tests against descend-leftover-max, so a
            // short reach here reads as "the layer is spent" and sinks the body. It is the BOX
            // and not the aim point on purpose: the named aperture reaches a block by naming it
            // and casts no ray, so work the crosshair cannot touch is still work. See
            // BlockReachPolicy.
            if (BlockReachPolicy.nearestDistSq(eyePos.x, eyePos.y, eyePos.z,
                    pos.getX(), pos.getY(), pos.getZ()) > rangeSq) continue;
            BlockEval e = scanner.evalAt(playerPos, pos);
            if (e.state.isAir() || e.hardness < 0 || e.breakDelta <= 0f) continue;
            if (!e.accessible || !scanner.reachableFromEye(pos)) continue;
            if (++n > cap) return n;                      // saturate; nobody needs the rest
        }
        return n;
    }

    private boolean computeDescendNow() {
        if (cfg.mineMode.get() != MineMode.Sweep) return false;
        if (mc.player == null || mc.level == null || scanner.isEmpty()) return false;

        BlockPos playerPos = mc.player.blockPosition();

        // Depth cap (free-Sweep top-band strip-mining): refuse to dig below the
        // allowed band while it still has workable mass above the cap, so the
        // selectors work the walls/upper mass instead. Escape valve: an empty band
        // lets descent proceed rather than lock up. The cap ALSO revokes the floor
        // outright in floorAllowed — refusing the decision here is not enough on its
        // own. See DescentDepthPolicy.
        if (capped()) return false;

        // The walk hold is NOT re-checked here: descendNow()'s own guard already refuses
        // (and clears the commitment) before this runs, and one rule spelled out twice is
        // how the depth cap came to bind in one place and not the other.
        //
        // Thin upper layer? See upperReachable() — the count is shared with the layer
        // dwell so the brake releases exactly when this trigger wants to fire.
        if (upperReachable() > leftoverMax()) return false;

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
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int depth = 1; depth <= DESCEND_FLOOR_SOLID_MIN; depth++) {
            m.set(playerPos.getX(), playerPos.getY() - depth, playerPos.getZ());
            if (!scanner.contains(m)) break;
            BlockState bs = mc.level.getBlockState(m);
            if (bs.isAir() || !bs.getFluidState().isEmpty()
                    || bs.getDestroySpeed(mc.level, m) < 0) break;
            floorMass++;
        }

        return LayerDescentPolicy.descendNow(
            upperReachable(), floorMass, leftoverMax(), DESCEND_FLOOR_SOLID_MIN);
    }

    // ------------------------------------------------------------------ brakes

    /**
     * Whether the free-Sweep depth cap is suppressing descent this tick.
     *
     * <p>This is the cap's <em>only</em> authority, and it has to reach further
     * than {@link #descendNow()}: refusing the descend decision alone never
     * bounded the depth, because {@link #floorAllowed} grants the floor
     * independently whenever no near at-or-above walk target exists.
     */
    public boolean capped() {
        if (cappedValid) return cappedTick;
        cappedValid = true;
        cappedTick = computeCapped();
        return cappedTick;
    }

    private boolean computeCapped() {
        if (mc.player == null) return false;
        if (!capGoverns()) return false;
        int maxDepth = cfg.maxDescentDepth.get();
        if (maxDepth <= 0 || cycleTopY == Integer.MIN_VALUE) return false;
        int feetY = mc.player.blockPosition().getY();
        // The probe Y is NOT simply cycleTopY - maxDepth: the scan set this reads is
        // banded to feet +/- 3, so past a certain depth that Y sits above everything
        // the scanner can hold and the starvation valve hangs open for good. See
        // DescentDepthPolicy#starvationProbeY.
        return DescentDepthPolicy.capped(feetY, cycleTopY, maxDepth,
            massAbove(DescentDepthPolicy.starvationProbeY(feetY, cycleTopY, maxDepth)));
    }

    /** Whether the layer dwell is holding the floor shut this tick. Free-Sweep
     *  only, exactly like the depth cap. */
    public boolean dwelling() {
        if (dwellingValid) return dwellingTick;
        dwellingValid = true;
        dwellingTick = computeDwelling();
        return dwellingTick;
    }

    private boolean computeDwelling() {
        if (mc.player == null) return false;
        if (!capGoverns()) return false;
        int dwell = cfg.layerDwellTicks.get();
        if (dwell <= 0) return false;
        // Reach-scoped, NOT massAbove(feetY - 1). The scan sphere is ~14 blocks, so that
        // question was answered YES by any nearby wall or ceiling and the release never
        // fired — the floor was shut for the whole dwell every layer, exactly when the
        // reachable mass had run out and there was nothing else to mine. See
        // LayerDwellPolicy. The same count the descend trigger uses, so the hold lifts
        // precisely when the trigger wants to act.
        return LayerDwellPolicy.held(layerAgeTicks, dwell,
            upperReachable() > leftoverMax());
    }

    /**
     * Any in-list block strictly above {@code y} — the depth cap's starvation input,
     * asked about {@link DescentDepthPolicy#starvationProbeY} and nothing else.
     *
     * <p>The scan set is, in free mode, a sphere of {@code search-range} — so this answers
     * "within about fourteen blocks", never "in the mine". The cap wants that WIDE
     * question: it is deciding whether the whole band still has anything worth walking
     * to, and a cap released on reach-local emptiness would yield every time the miner
     * opened a pocket, which is the boring-to-the-bottom failure it exists to prevent.
     *
     * <p>The layer dwell deliberately does NOT use this — see {@link #computeDwelling}.
     * It is deciding something narrower ("is there work HERE, or should I drop a layer"),
     * and answering that with a fourteen-block sphere is what shut the floor for three
     * seconds on every layer.
     *
     * <p><b>The free-Sweep scan band bounds this.</b> Since the band, the scan set spans
     * only {@code feet - 3 .. feet + 3}, so "above the band floor" is in practice "in the
     * wall beside me" rather than "anywhere in fourteen blocks". The cap therefore still
     * holds in the case it was built for — standing at cap depth with mass around — and
     * yields when the miner is in a genuinely cleared pocket, which is the case where
     * descending was always the right answer.
     *
     * <p><b>That coupling was flagged here as the thing to watch, and it is what went
     * wrong.</b> The caller used to pass {@code cycleTopY - maxDepth} raw, which climbs
     * above the band's own ceiling once the miner is {@code maxDepth + 3} down — no
     * scanned block can exceed it, so this returned false by construction and the cap
     * released permanently ({@code depth 8/5 c0%}). The probe Y is now clamped to the
     * feet, which is what keeps every answer informative; see
     * {@link DescentDepthPolicy#starvationProbeY}. Do not hand this a raw band floor again.
     *
     * <p>Early-outs on the first qualifying block.
     */
    private boolean massAbove(int y) {
        for (BlockPos pos : scanner.blocks) {
            if (pos.getY() > y) return true;
        }
        return false;
    }
}
