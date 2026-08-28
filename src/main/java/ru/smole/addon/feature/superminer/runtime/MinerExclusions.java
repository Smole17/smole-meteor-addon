package ru.smole.addon.feature.superminer.runtime;

import ru.smole.addon.feature.superminer.WalkStarvationPolicy;
import ru.smole.addon.feature.superminer.WalkTargetExclusions;

public final class MinerExclusions {

    private static final int WALK_EXCLUSION_TTL = 600;
    private static final int WALK_EXCLUSION_CLEAR_COOLDOWN = 100;
    private static final int STUCK_BLOCK_TTL = 200;

    private WalkTargetExclusions walk = new WalkTargetExclusions(WALK_EXCLUSION_TTL);
    private WalkTargetExclusions stuck = new WalkTargetExclusions(STUCK_BLOCK_TTL);
    private int walkClearCooldown = 0;

    public void reset() {
        walk = new WalkTargetExclusions(WALK_EXCLUSION_TTL);
        stuck = new WalkTargetExclusions(STUCK_BLOCK_TTL);
        walkClearCooldown = 0;
    }

    public void tick() {
        walk.tick();
        stuck.tick();
        if (walkClearCooldown > 0) walkClearCooldown--;
    }

    public boolean walkExcluded(long key) {
        return walk.isExcluded(key);
    }

    public void excludeWalk(long key) {
        walk.exclude(key);
    }

    public void clearWalk() {
        walk.clear();
    }

    public boolean tryStarvationClear(boolean scanFoundNothing) {
        if (!WalkStarvationPolicy.shouldClearExclusions(
                scanFoundNothing, walk.size(), walkClearCooldown)) {
            return false;
        }
        walk.clear();
        walkClearCooldown = WALK_EXCLUSION_CLEAR_COOLDOWN;
        return true;
    }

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
