package ru.smole.addon.feature.superminer.runtime;

import ru.smole.addon.feature.superminer.WalkStarvationPolicy;
import ru.smole.addon.feature.superminer.WalkTargetExclusions;

/**
 * The two "don't go back there" sets, and the safety valve that stops them
 * starving the miner.
 *
 * <p><b>walk</b> — walk targets that could not be reached or worked. Excluded by
 * cluster, not by block: a single-block exclusion lets the target scan
 * immediately re-nominate an adjacent block of the same unworkable mass.
 *
 * <p><b>stuck</b> — blocks that would not break under a held crosshair
 * (server-protected, occluding, wrong tool). Every mining selector skips them
 * for a TTL so the sweep never freezes on one at 0 BPS, which is a public-server
 * tell.
 *
 * <p>Both are TTL sets rather than permanent bans, so a block that was
 * genuinely-slow-but-breakable, or a mass that only looked unwalkable from where
 * the miner stood at the time, is retried later instead of written off.
 */
public final class MinerExclusions {

    private static final int WALK_EXCLUSION_TTL = 600; // 30s: retry failed walk targets later
    private static final int WALK_EXCLUSION_CLEAR_COOLDOWN = 100; // 5s: rate-limit the starvation safety-clear
    private static final int STUCK_BLOCK_TTL = 200; // ~10s

    private WalkTargetExclusions walk = new WalkTargetExclusions(WALK_EXCLUSION_TTL);
    private WalkTargetExclusions stuck = new WalkTargetExclusions(STUCK_BLOCK_TTL);
    private int walkClearCooldown = 0;

    public void reset() {
        walk = new WalkTargetExclusions(WALK_EXCLUSION_TTL);
        stuck = new WalkTargetExclusions(STUCK_BLOCK_TTL);
        walkClearCooldown = 0;
    }

    /** Age both sets one tick and run down the starvation-clear cooldown. */
    public void tick() {
        walk.tick();
        stuck.tick();
        if (walkClearCooldown > 0) walkClearCooldown--;
    }

    // ------------------------------------------------------------------- walk

    public boolean walkExcluded(long key) {
        return walk.isExcluded(key);
    }

    public void excludeWalk(long key) {
        walk.exclude(key);
    }

    public void clearWalk() {
        walk.clear();
    }

    /**
     * Safety valve: a session-long build-up of walk-target exclusions can bury
     * every workable mass, so the scan finds nothing and the miner idles until
     * 30s TTLs expire — the "toggle it off and on to reposition again" bug. When
     * starved, wipe the set once (rate-limited) so the caller can re-scan: the
     * automatic equivalent of that manual toggle.
     *
     * @return true when the set was cleared and a re-scan is warranted
     */
    public boolean tryStarvationClear(boolean scanFoundNothing) {
        if (!WalkStarvationPolicy.shouldClearExclusions(
                scanFoundNothing, walk.size(), walkClearCooldown)) {
            return false;
        }
        walk.clear();
        walkClearCooldown = WALK_EXCLUSION_CLEAR_COOLDOWN;
        return true;
    }

    // ------------------------------------------------------------------ stuck

    public boolean stuckExcluded(long key) {
        return stuck.isExcluded(key);
    }

    public void excludeStuck(long key) {
        stuck.exclude(key);
    }

    public int stuckSize() {
        return stuck.size();
    }
}
