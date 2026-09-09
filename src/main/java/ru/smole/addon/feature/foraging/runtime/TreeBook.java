package ru.smole.addon.feature.foraging.runtime;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import ru.smole.addon.feature.foraging.HologramTreeMatch;
import ru.smole.addon.feature.foraging.HologramTreeMatch.Sighting;
import ru.smole.addon.feature.foraging.TreeAvailabilityPolicy;
import ru.smole.addon.feature.foraging.TreeAvailabilityPolicy.State;
import ru.smole.addon.feature.foraging.TreeCommitPolicy;
import ru.smole.addon.feature.foraging.TreeComponents;
import ru.smole.addon.feature.foraging.TreeComponents.Tree;
import ru.smole.addon.feature.foraging.TreeGatePolicy;
import ru.smole.addon.feature.foraging.TreeKind;

/**
 * Every tree the module knows: its blocks, its clocks, its state, and which one is being
 * worked. Rebuilt from the gated scan plus a probe around every label — the scan cannot
 * show a blocked tree, so blocked trees are remembered here by id with their keys cached,
 * and a regenerating tree the scan never saw is found from its label.
 *
 * <p>What leaves this class: {@link #gate(long)} for the scanner and {@link #committedId()}
 * for the module. A key passes the gate when it is a log of an enabled kind, no
 * non-workable tree owns it and, once a tree is committed, that tree owns it.
 */
public final class TreeBook {

    public static final long NEVER = TreeAvailabilityPolicy.NEVER;
    public static final long NONE = TreeCommitPolicy.NONE;
    /** Blocks probed around a label so a regenerating tree outside the gated scan is still found. */
    public static final int PROBE_RADIUS = 4;
    private static final int SAMPLE_LIMIT = 4;

    public interface Config {
        long nowMs();
        double hologramRadius();
        long memoryMs();
        long stallExcludeMs();
        /** How far labels are scanned; inside it "no label" means "ready", outside it means nothing. */
        double labelScanRadius();
        boolean kindEnabled(TreeKind kind);
        boolean toolFor(TreeKind kind);
    }

    public static final class Record {
        public final long id;
        public Tree tree;
        public State state = State.AVAILABLE;
        public boolean eligible;
        public long lastRegenSeenMs = NEVER;
        public long doneAtMs = NEVER;
        public long stalledAtMs = NEVER;
        public long lastSeenInScanMs = NEVER;
        public int lastPercent = -1;
        public int hits;

        Record(Tree tree) {
            this.id = tree.id();
            this.tree = tree;
        }
    }

    public record Refresh(boolean gateChanged, boolean commitChanged) {}

    private final Minecraft mc = Minecraft.getInstance();
    private final Config cfg;
    private final Map<Long, Record> records = new HashMap<>();
    private final Set<Long> seeds = new HashSet<>();
    private Set<Long> blocked = new HashSet<>();
    private long[] committedKeys = null;
    private long committedId = NONE;

    public int known, eligible, regenerating, done, stalled, matched, unmatched;
    public final List<String> unmatchedSamples = new ArrayList<>();

    public TreeBook(Config cfg) {
        this.cfg = cfg;
    }

    public void reset() {
        records.clear();
        blocked = new HashSet<>();
        committedKeys = null;
        committedId = NONE;
        known = eligible = regenerating = done = stalled = matched = unmatched = 0;
        unmatchedSamples.clear();
    }

    public boolean gate(long key) {
        if (mc.level == null) return false;
        TreeKind kind = kindAt(key);
        return TreeGatePolicy.passes(kind, cfg.kindEnabled(kind), blocked.contains(key),
            committedKeys != null, committedKeys != null && Arrays.binarySearch(committedKeys, key) >= 0);
    }

    public long committedId() {
        return committedId;
    }

    public Record committed() {
        return committedId == NONE ? null : records.get(committedId);
    }

    public TreeKind committedKind() {
        Record r = committed();
        return r == null ? null : r.tree.kind();
    }

    public Collection<Record> records() {
        return Collections.unmodifiableCollection(records.values());
    }

    public Refresh refresh(Collection<BlockPos> scanned, List<Sighting> sightings) {
        if (mc.player == null || mc.level == null) return new Refresh(false, false);
        long now = cfg.nowMs();

        seeds.clear();
        for (BlockPos p : scanned) seeds.add(p.asLong());
        for (Sighting s : sightings) probeAround(s);
        List<Tree> trees = TreeComponents.build(seeds, this::kindAt);

        for (Tree tree : trees) {
            Record r = records.get(tree.id());
            if (r == null) {
                r = new Record(tree);
                records.put(tree.id(), r);
            } else {
                r.tree = tree;
            }
            r.lastSeenInScanMs = now;
        }

        matched = unmatched = 0;
        unmatchedSamples.clear();
        for (Sighting s : sightings) {
            Tree tree = HologramTreeMatch.match(s, trees, cfg.hologramRadius());
            if (tree == null) {
                unmatched++;
                if (unmatchedSamples.size() < SAMPLE_LIMIT) {
                    unmatchedSamples.add(String.format(java.util.Locale.ROOT, "%s %d%% @%.1f,%.1f,%.1f",
                        s.kind(), s.percent(), s.x(), s.y(), s.z()));
                }
                continue;
            }
            Record r = records.get(tree.id());
            r.lastRegenSeenMs = now;
            r.lastPercent = s.percent();
            r.doneAtMs = NEVER;   // a label supersedes "done": the server has taken over the clock
            matched++;
        }

        double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();
        double scanSq = cfg.labelScanRadius() * cfg.labelScanRadius();
        long memory = cfg.memoryMs();
        long stallExclude = cfg.stallExcludeMs();

        known = eligible = regenerating = done = stalled = 0;
        List<TreeCommitPolicy.Candidate> candidates = new ArrayList<>();
        Set<Long> newBlocked = new HashSet<>();

        Iterator<Record> it = records.values().iterator();
        while (it.hasNext()) {
            Record r = it.next();
            boolean forgotten = now - r.lastSeenInScanMs >= memory
                && (r.lastRegenSeenMs == NEVER || now - r.lastRegenSeenMs >= memory)
                && (r.doneAtMs == NEVER || now - r.doneAtMs >= memory)
                && (r.stalledAtMs == NEVER || now - r.stalledAtMs >= stallExclude);
            if (forgotten && r.id != committedId) {
                it.remove();
                continue;
            }
            known++;

            boolean near = r.tree.nearestDistSq(px, py, pz) <= scanSq;
            r.state = TreeAvailabilityPolicy.state(now, r.lastRegenSeenMs, near,
                r.doneAtMs, r.stalledAtMs, memory, stallExclude);
            switch (r.state) {
                case REGENERATING -> regenerating++;
                case DONE -> done++;
                case STALLED -> stalled++;
                case AVAILABLE -> { }
            }

            TreeKind kind = r.tree.kind();
            boolean workable = r.state == State.AVAILABLE && cfg.kindEnabled(kind) && cfg.toolFor(kind);
            r.eligible = workable && r.lastSeenInScanMs == now;
            if (r.eligible) eligible++;
            if (!workable) {
                for (long key : r.tree.keys()) newBlocked.add(key);
            }
            candidates.add(new TreeCommitPolicy.Candidate(r.id, r.tree.nearestHorizontalDistSq(px, pz), r.eligible));
        }

        long chosen = TreeCommitPolicy.choose(committedId, candidates);
        boolean commitChanged = chosen != committedId;
        if (commitChanged) {
            committedId = chosen;
            Record r = committed();
            if (r != null) r.hits = 0;
        }
        long[] newCommitted = chosen == NONE ? null : records.get(chosen).tree.keys();

        boolean gateChanged = !newBlocked.equals(blocked) || !Arrays.equals(newCommitted, committedKeys);
        blocked = newBlocked;
        committedKeys = newCommitted;
        return new Refresh(gateChanged, commitChanged);
    }

    /** A progress line for {@code kind}: credited to the committed tree when the kinds agree. */
    public boolean creditProgress(TreeKind kind, int percent) {
        Record r = committed();
        if (r == null || kind == null || r.tree.kind() != kind) return false;
        r.hits++;
        r.lastPercent = percent;
        return true;
    }

    /** The committed tree paid out. It is released on the next refresh, when its state reads DONE. */
    public void markDone() {
        Record r = committed();
        if (r != null) r.doneAtMs = cfg.nowMs();
    }

    public void markStalled() {
        Record r = committed();
        if (r != null) r.stalledAtMs = cfg.nowMs();
    }

    private TreeKind kindAt(long key) {
        return ForagingBlocks.kindOf(mc.level.getBlockState(BlockPos.of(key)));
    }

    private void probeAround(Sighting s) {
        int cx = (int) Math.floor(s.x()), cy = (int) Math.floor(s.y()), cz = (int) Math.floor(s.z());
        BlockPos.MutableBlockPos probe = new BlockPos.MutableBlockPos();
        for (int dx = -PROBE_RADIUS; dx <= PROBE_RADIUS; dx++) {
            for (int dy = -PROBE_RADIUS; dy <= PROBE_RADIUS; dy++) {
                for (int dz = -PROBE_RADIUS; dz <= PROBE_RADIUS; dz++) {
                    probe.set(cx + dx, cy + dy, cz + dz);
                    if (ForagingBlocks.kindOf(mc.level.getBlockState(probe)) == s.kind()) {
                        seeds.add(probe.asLong());
                    }
                }
            }
        }
    }
}
