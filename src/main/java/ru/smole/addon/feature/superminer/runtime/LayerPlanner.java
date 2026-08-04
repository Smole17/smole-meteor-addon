package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.math.BlockPos;
import ru.smole.addon.feature.superminer.BandExit;
import ru.smole.addon.feature.superminer.LayerClearPolicy;
import ru.smole.addon.feature.superminer.ListMode;
import ru.smole.addon.feature.superminer.MinerState;

import java.util.BitSet;
import java.util.Comparator;
import java.util.function.Supplier;

/**
 * When to give up on the current layer and drop to the next one.
 *
 * <p>{@link MiningArea} knows WHICH band is being worked and what its bounds
 * are; this decides WHEN to change it. Splitting the two is what keeps the
 * dependency graph acyclic — the scanner needs the bounds, and this needs the
 * scanner.
 *
 * <p><b>A band does not have to be mined clean.</b> {@code layer-clear-percent}
 * says how much of it is enough; past that, the band is left the moment nothing
 * is workable within reach. See {@link LayerClearPolicy} for what the percentage
 * is measured against and why the endgame of a band is worth skipping at all.
 *
 * <p><b>Two watchdogs, because one was not enough.</b> {@link #layerStuckCounter}
 * counts ticks with nothing workable in reach — but it is candidate-gated, so any
 * block drifting into range for a single tick re-arms it, and the field diag
 * showed exactly that: 1-4 MINING ticks every few seconds, zero breaks, W20/20,
 * the band never advancing. So {@link #layerTrekTicks} counts WALKING ticks since
 * the last real BREAK instead. Progress in a band is a break, not a sighting.
 * It is WALKING-only so a slow block under the crosshair can never trip it.
 *
 * <p><b>A band left at the CLEAR PERCENT is written off.</b> Leaving a remnant in
 * every band piles leftovers up ABOVE the miner, and the nearest band that still
 * has blocks would then point it upward at blocks it cannot climb to — ladder
 * ascent and layer ascent are both tombstoned. So {@link #retired} records those
 * bands and {@link #closestLayerWithBlocks} skips them: the miner only ever looks
 * down. When there is nothing left to look down at, {@link #exhausted} stands the
 * body still (see the state machine's stand-down) until the mine comes back.
 * Scavenging the last three blocks of a written-off band is the slowest mining
 * there is and the most obvious tell there is.
 *
 * <p><b>A band left by a WATCHDOG is not.</b> Both watchdogs, and an empty scan,
 * measure the spot the body is standing in — not the band. Writing the band off on
 * their word cost the 2026-08-04 session its throughput: {@code layer 1/7 19%/40
 * ret1}, a band 81% intact retired by three seconds of local starvation and never
 * mined again, seven of those and the mine stands down. See {@link BandExit}. They
 * put the band on a relocation cooldown instead ({@link #bandCooldown}), which
 * breaks the take-it-straight-back loop the write-off was breaking without
 * throwing the mass away.
 *
 * <p>Two signals hand the mine back, and both are cheap: the reset teleport
 * lifting the player above the band it was working ({@link
 * LayerClearPolicy#liftedOffBand}), and the band under the miner growing past its
 * baseline ({@link LayerClearPolicy#regenerated}).
 */
public final class LayerPlanner {

    private static final int LAYER_STUCK_THRESHOLD = 60;
    /** WALKING ticks in one band with zero breaks before the band is written off
     *  and the miner descends (~5s). */
    private static final int LAYER_TREK_THRESHOLD = 100;
    /** Ticks the band must stay BOTH cleared and starved before it is left behind.
     *  Half a second, so a one-tick raycast flicker cannot drop a band. */
    private static final int LAYER_CLEARED_SETTLE_TICKS = 10;

    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final MinerSettings cfg;
    private final MiningArea area;
    private final BlockScanner scanner;
    private final MinerExclusions exclusions;
    private final TargetSelector selector;
    private final PathPilot path;
    private final Supplier<MinerState> state;

    private int layerStuckCounter = 0;
    /** WALKING ticks spent in the current band without a single break. Reset ONLY
     *  by a real break (and by a band change) — resetting it on a mere in-range
     *  candidate is exactly the starvation that pins layerStuckCounter, since the
     *  mine-vs-walk gate walks straight past those. */
    private int layerTrekTicks = 0;

    /** The band's census when it became current; see {@link LayerClearPolicy}. */
    private int bandBaseline = LayerClearPolicy.UNSET;
    /** Consecutive ticks the band has been cleared and starved. */
    private int clearedSettleTicks = 0;
    /** Bands written off at the clear percent, by index. Permanent for the session. */
    private final BitSet retired = new BitSet();
    /** Ticks left on each band's relocation cooldown, by index — a band left for a
     *  POSITIONAL reason, held out of the picker just long enough that it is not
     *  taken straight back. Grown to fit; the indices are the same ones
     *  {@link #retired} uses, so both track a corner drag equally well. */
    private int[] bandCooldown = new int[0];
    /** Why the band was last left. Diagnostics only — the {@code layer} token could
     *  say a band had gone but not which of four rules took it, and reconstructing
     *  that from tick counts after the fact cost a session. */
    private BandExit lastExit = null;
    /** Nothing left to descend into that has not been written off. */
    private boolean exhausted = false;

    public LayerPlanner(MinerSettings cfg, MiningArea area, BlockScanner scanner,
                        MinerExclusions exclusions, TargetSelector selector, PathPilot path,
                        Supplier<MinerState> state) {
        this.cfg = cfg;
        this.area = area;
        this.scanner = scanner;
        this.exclusions = exclusions;
        this.selector = selector;
        this.path = path;
        this.state = state;
    }

    public void reset() {
        // Start on the nearest layer that still has blocks: starting at the top
        // while standing at the bottom of a shaft points every walk target at
        // unreachable ceiling blocks, and starting on the already spent layer
        // underfoot never mines anything.
        clearBandHolds();
        area.setCurrentLayerIndex(startLayer());
        onBandChanged();
    }

    /**
     * Layer mining is not in force this tick. A write-off means nothing outside the
     * mode, and keeping one across a toggle would leave the body standing when the
     * operator switches banding back on — {@link #tick} is not called at all while
     * the mode is off, so nothing else would ever clear it.
     */
    public void onModeOff() {
        clearBandHolds();
    }

    /** Every bar that keeps a band out of the picker, dropped together. Retirement
     *  and the cooldown are always cleared by the same events — a mode toggle, a
     *  restart, the mine coming back — and splitting them is how one of them gets
     *  forgotten on a path. */
    private void clearBandHolds() {
        retired.clear();
        java.util.Arrays.fill(bandCooldown, 0);
        exhausted = false;
        // The reason belongs to the run that is ending. Carrying "x:starved" across a
        // reset teleport would put the previous cycle's fault on the next cycle's line.
        lastExit = null;
    }

    /** Ticks left on a band's relocation cooldown; 0 for any band never held. */
    private int cooldownOf(int layer) {
        return layer >= 0 && layer < bandCooldown.length ? bandCooldown[layer] : 0;
    }

    private void holdBand(int layer, int ticks) {
        if (layer < 0) return;
        if (layer >= bandCooldown.length) {
            bandCooldown = java.util.Arrays.copyOf(bandCooldown, Math.max(layer + 1, area.totalLayers()));
        }
        bandCooldown[layer] = ticks;
    }

    /**
     * Run every band's cooldown down by a tick, and notice when the last one lifts.
     *
     * <p>Runs even while {@link #exhausted}, and that is the point: a mine written
     * off because every band was still COOLING is not worked out, and without this
     * the stand-down would outlive its own reason and hold the body still for the
     * rest of the session. The re-check is paid for only on the tick a cooldown
     * actually reaches zero — {@link #closestLayerWithBlocks} walks the box and is
     * far too dear to ask every tick.
     */
    private void tickBandCooldowns() {
        boolean lifted = false;
        for (int i = 0; i < bandCooldown.length; i++) {
            if (bandCooldown[i] <= 0) continue;
            bandCooldown[i] = LayerClearPolicy.coolDown(bandCooldown[i]);
            if (bandCooldown[i] == 0) lifted = true;
        }
        if (lifted && exhausted) reopenIfWorkable();
    }

    /** A cooldown lifted while the mine was written off: take the nearest band that
     *  is workable again, if there is one. */
    private void reopenIfWorkable() {
        int best = closestLayerWithBlocks();
        if (best < 0) return;
        exhausted = false;
        moveToBand(best);
    }

    public int layerTrekTicks() {
        return layerTrekTicks;
    }

    /**
     * Whether the mine is worked out and the body should stand still. Gated on the
     * mode as well as the flag: turning layer mining off mid-session must not leave
     * a stale write-off freezing the module.
     */
    public boolean exhausted() {
        return exhausted && cfg.useArea.get() && cfg.layerMining.get();
    }

    /**
     * The {@code layer} diagnostics token: band index (0-based, as the code counts
     * them) / total, mined% / threshold, how many bands have been written off, how
     * many are cooling, and which rule last took a band. {@code wait} means the mine
     * is worked out and the miner is deliberately idle — the one thing a silent
     * session needs to distinguish from a wedge.
     *
     * <p>The exit reason is the token that was missing. {@code ret1} said a band had
     * gone but not which of four rules took it, and the 2026-08-04 session had to be
     * reconstructed from tick arithmetic to find out. {@code x:starved} against a
     * band left well under its threshold names the fault outright.
     */
    public String statusToken() {
        if (!cfg.useArea.get() || !cfg.layerMining.get()) return "off";
        String band = area.currentLayerIndex() + "/" + area.totalLayers();
        String exit = lastExit == null ? "" : " x:" + lastExit.label();
        if (exhausted) return band + " wait" + exit;
        int pct = bandBaseline > 0
            ? Math.max(0, (bandBaseline - scanner.blocks.size()) * 100 / bandBaseline)
            : 0;
        int cooling = 0;
        for (int ticks : bandCooldown) if (ticks > 0) cooling++;
        return band + " " + pct + "%/" + cfg.layerClearPercent.get()
            + " ret" + retired.cardinality()
            + (cooling > 0 ? " cool" + cooling : "")
            + exit;
    }

    /** A block broke: this band is producing, so it is not a dead trek. */
    public void onBlockBroke() {
        layerTrekTicks = 0;
    }

    public void tick() {
        if (mc.player == null) return;

        // Recalculate layer if player is far from current one. This is also where the
        // mine's reset teleport is caught, so it must run even while exhausted.
        recalculateLayerIfNeeded();

        // Relocation cooldowns, before the stand-down check below: the last one
        // lifting is itself a reason the mine is workable again.
        tickBandCooldowns();

        // The band census, and the two questions asked of it. regenerated() has to be
        // asked BEFORE trackBaseline absorbs the growth, or the signal is lost.
        int remaining = scanner.blocks.size();
        if (LayerClearPolicy.regenerated(bandBaseline, remaining)) resume();
        bandBaseline = LayerClearPolicy.trackBaseline(bandBaseline, remaining);

        // Worked out with nowhere left to go: the state machine is holding the body
        // still, and there is no band bookkeeping left to do until the mine returns.
        if (exhausted) return;

        if (scanner.blocks.isEmpty()) {
            leaveBand(BandExit.EMPTY);
            return;
        }

        // "Workable", not merely "reachable": a reachable-but-unmineable
        // block (floor vetoed by the dig-down rule, wrong tool) must still
        // count as stuck so the layer advances instead of hanging.
        boolean hasWorkable = selector.hasMineableCandidate();
        if (!hasWorkable) {
            layerStuckCounter++;
            if (layerStuckCounter >= LAYER_STUCK_THRESHOLD) {
                leaveBand(BandExit.STARVED);
                return;
            }
        } else {
            layerStuckCounter = 0;
        }

        // Enough of the band is gone: leave the rest. The threshold PERMITS; running
        // out of work within reach TRIGGERS — so the miner clears the face around it
        // and falls, rather than crossing the mine after the leftovers. Because the
        // trigger requires nothing workable in reach, the column under the feet is
        // spent too by the time it fires, which is what puts the next band directly
        // underfoot and lets DigDownPolicy grant the floor with no further change.
        clearedSettleTicks = LayerClearPolicy.settle(clearedSettleTicks,
            LayerClearPolicy.cleared(bandBaseline, remaining, cfg.layerClearPercent.get()),
            hasWorkable);
        if (clearedSettleTicks >= LAYER_CLEARED_SETTLE_TICKS) {
            leaveBand(BandExit.CLEARED);
            return;
        }

        // Trek watchdog. layerStuckCounter above is candidate-gated, so any
        // block drifting into range for a single tick re-arms it — and the diag
        // showed exactly that: 1-4 MINING ticks every few seconds, 0 breaks,
        // W20/20, the band never advancing. Progress in a band is a BREAK, so
        // count WALKING ticks since the last one instead: past
        // LAYER_TREK_THRESHOLD the remaining mass is not workable from here and
        // descending beats walking further. WALKING-only, so a slow block under
        // the crosshair cannot trip it.
        if (state.get() == MinerState.WALKING && ++layerTrekTicks >= LAYER_TREK_THRESHOLD) {
            leaveBand(BandExit.TREKKED);
        }
    }

    /**
     * Leave the current band and take the next one down.
     *
     * <p>Every exit goes through here, so the bar that keeps the band out of the
     * picker afterwards cannot be forgotten on one path — nor applied to all four
     * alike, which is the bug this shape replaces. {@link BandExit#writesOff()}
     * decides which bar: a band left at the clear percent is gone for the session,
     * a band left by a watchdog only cools.
     */
    private void leaveBand(BandExit reason) {
        int left = area.currentLayerIndex();
        lastExit = reason;
        if (reason.writesOff()) {
            retired.set(left);
        } else {
            holdBand(left, LayerClearPolicy.RELOCATE_COOLDOWN_TICKS);
        }
        if (tryNextLayer()) {
            scanner.rescan();
            return;
        }
        // No band below. For a write-off that settles it: by construction the only
        // bands left are ABOVE (the index has walked every one below this), and a band
        // above is blocks the miner cannot climb to. Sending it after those buys a few
        // seconds of walking under an unreachable mass before a watchdog fires again.
        // Standing still is both the faster answer and the human one.
        //
        // A watchdog exit is the opposite case and used to be swept in with it: the
        // mass is still down here, it just was not reachable from the spot the body had
        // walked itself into. So re-pick the nearest band that is neither written off
        // nor cooling — the pre-2026-08-04 restartFromClosestLayer, with the cooldown
        // doing the job its 100-tick timer used to do — and stand down only if even
        // that comes back empty.
        if (!reason.writesOff()) {
            int best = closestLayerWithBlocks();
            if (best >= 0 && best != left) {
                moveToBand(best);
                return;
            }
        }
        exhaust();
    }

    /** Switch to a band and drop everything scoped to the old one. Shared by every
     *  path that moves the index sideways rather than one step down. */
    private void moveToBand(int layer) {
        area.setCurrentLayerIndex(layer);
        onBandChanged();
        exclusions.clearWalk();
        selector.clearWalkTargetCache();
        scanner.rescan();
    }

    /**
     * Write the mine off and stand down.
     *
     * <p>The baseline is re-taken here on purpose: a band abandoned with a remnant of
     * 100 out of 400 would otherwise refill to 400, which is not MORE than its 400
     * baseline, {@link LayerClearPolicy#regenerated} would stay false and the miner
     * would wait out a full mine forever.
     */
    private void exhaust() {
        exhausted = true;
        bandBaseline = scanner.blocks.size();
        clearedSettleTicks = 0;
    }

    /**
     * The band grew under the miner: the mine regenerated. Take every write-off back
     * and carry on from the band already being worked — the growth WAS in this band,
     * so it is the right one to work, and the normal restart/recalculate paths pick
     * another if it turns out to be spent.
     */
    private void resume() {
        clearBandHolds();
        onBandChanged();
        exclusions.clearWalk();
        selector.clearWalkTargetCache();
        scanner.rescan();
    }

    /** Per-band state, cleared everywhere the band index moves. */
    private void onBandChanged() {
        bandBaseline = LayerClearPolicy.UNSET;
        clearedSettleTicks = 0;
        layerStuckCounter = 0;
        layerTrekTicks = 0;
    }

    /** The band to start on: nearest with blocks, else nearest by Y. */
    private int startLayer() {
        if (mc.player == null || !cfg.useArea.get() || !cfg.layerMining.get()) return 0;
        int best = closestLayerWithBlocks();
        return best >= 0 ? best : nearestLayerByY();
    }

    /**
     * The nearest band that still contains mineable blocks and has NOT been written
     * off, or -1 when there is none. Plain nearest-by-Y stranded the module after it
     * finished the bottom: the closest layer was the empty one it was standing in,
     * while untouched upper layers waited forever. Skipping the written-off ones is
     * what keeps the miner from turning round and targeting leftovers above it, which
     * it cannot climb to.
     */
    private int closestLayerWithBlocks() {
        if (mc.player == null || !cfg.useArea.get() || !cfg.layerMining.get()) return -1;
        for (int layer : layersNearestFirst()) {
            if (!LayerClearPolicy.pickable(retired.get(layer), cooldownOf(layer))) continue;
            if (layerHasBlocks(layer)) return layer;
        }
        return -1;
    }

    /** Fallback when no band has blocks: the nearest one, empty or not. */
    private int nearestLayerByY() {
        Integer[] order = layersNearestFirst();
        return order.length > 0 ? order[0] : 0;
    }

    /** Band indices, nearest to the player first, with a penalty for bands above. */
    private Integer[] layersNearestFirst() {
        if (mc.player == null) return new Integer[]{0};

        int playerY = mc.player.getBlockPos().getY();
        int totalLayers = area.totalLayers();
        Integer[] order = new Integer[totalLayers];
        for (int i = 0; i < totalLayers; i++) order[i] = i;
        java.util.Arrays.sort(order, Comparator.comparingInt(layer -> {
            int[] bounds = area.layerBounds(layer);
            if (playerY < bounds[0]) return bounds[0] - playerY + 5; // penalty for above
            if (playerY > bounds[1]) return playerY - bounds[1];
            return 0;
        }));
        return order;
    }

    /** Whether any block in the layer passes the mining filter — early-outs
     *  on the first match, so full-area cost is paid only for spent layers. */
    private boolean layerHasBlocks(int layerIndex) {
        if (mc.world == null) return false;

        int[] bounds = area.layerBounds(layerIndex);
        int minX = Math.min(cfg.pos1.get().getX(), cfg.pos2.get().getX());
        int maxX = Math.max(cfg.pos1.get().getX(), cfg.pos2.get().getX());
        int minZ = Math.min(cfg.pos1.get().getZ(), cfg.pos2.get().getZ());
        int maxZ = Math.max(cfg.pos1.get().getZ(), cfg.pos2.get().getZ());
        BlockPos.Mutable pos = new BlockPos.Mutable();

        for (int y = bounds[0]; y <= bounds[1]; y++) {
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    pos.set(x, y, z);
                    BlockState state = mc.world.getBlockState(pos);
                    if (state.isAir()) continue;
                    if (state.getHardness(mc.world, pos) < 0) continue;
                    Block block = state.getBlock();
                    if (cfg.listMode.get() == ListMode.Whitelist && !cfg.whitelist.get().contains(block)) continue;
                    if (cfg.listMode.get() == ListMode.Blacklist && cfg.blacklist.get().contains(block)) continue;
                    return true;
                }
            }
        }
        return false;
    }

    private void recalculateLayerIfNeeded() {
        if (mc.player == null || !cfg.useArea.get() || !cfg.layerMining.get()) return;

        int playerY = mc.player.getBlockPos().getY();
        int[] currentBounds = area.currentLayerBounds();
        if (currentBounds == null) return;

        int distanceToLayer;
        if (playerY < currentBounds[0]) distanceToLayer = currentBounds[0] - playerY;
        else if (playerY > currentBounds[1]) distanceToLayer = playerY - currentBounds[1];
        else distanceToLayer = 0;

        // Re-pick the layer as soon as the player is clearly off it (mine
        // reset teleports, falls): the old fixed threshold of 10 blocks left
        // shallow mines stuck on a buried stale layer with nothing workable.
        int tolerance = Math.max(4, cfg.layerHeight.get() + 2);

        // The mine's reset puts the player back on top of it, well above the band
        // being worked, and that is the one event that makes a written-off band worth
        // mining again. A fall is not a lift, so descending through the mine never
        // hands anything back. See LayerClearPolicy#liftedOffBand.
        if (LayerClearPolicy.liftedOffBand(playerY, currentBounds[1], tolerance)) {
            clearBandHolds();
        }

        if (distanceToLayer > tolerance) {
            int bestLayer = startLayer();
            if (bestLayer != area.currentLayerIndex()) moveToBand(bestLayer);
        }
    }

    private boolean tryNextLayer() {
        if (!cfg.useArea.get() || !cfg.layerMining.get()) return false;
        int nextLayer = area.currentLayerIndex() + 1;
        if (nextLayer < area.totalLayers()) {
            area.setCurrentLayerIndex(nextLayer);
            onBandChanged();
            exclusions.clearWalk();
            selector.clearWalkTargetCache();
            return true;
        }
        return false;
    }
}
