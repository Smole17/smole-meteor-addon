package ru.smole.addon.feature.superminer;

import java.util.HashMap;
import java.util.Map;

/**
 * TTL-based exclusion list for walk targets that proved unworkable: no spot
 * to stand on, or the player arrived and still could not mine them. Excluded
 * ids are skipped when picking the next block to walk to, so the miner tries
 * another block (or stands still) instead of wedging on the same target.
 * Entries expire so targets are retried after the world or the player moves.
 *
 * <p>Ids are {@code BlockPos.asLong()} values; the class is pure so it can be
 * unit-tested without Minecraft classes.
 */
public class WalkTargetExclusions {

    private final int ttlTicks;
    private final Map<Long, Integer> remaining = new HashMap<>();

    public WalkTargetExclusions(int ttlTicks) {
        this.ttlTicks = ttlTicks;
    }

    public void exclude(long id) {
        remaining.put(id, ttlTicks);
    }

    public boolean isExcluded(long id) {
        return remaining.containsKey(id);
    }

    /** Counts down every entry; call once per game tick. */
    public void tick() {
        remaining.entrySet().removeIf(entry -> {
            int left = entry.getValue() - 1;
            if (left <= 0) return true;
            entry.setValue(left);
            return false;
        });
    }

    public void clear() {
        remaining.clear();
    }

    public int size() {
        return remaining.size();
    }
}
