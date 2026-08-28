package ru.smole.addon.feature.superminer;

import java.util.HashMap;
import java.util.Map;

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
