package ru.smole.addon.feature.superminer.failsafe;

import java.util.HashMap;
import java.util.Map;

public final class ProximityProbe {

    private final Map<Integer, Long> firstSeenMs = new HashMap<>();

    public boolean tick(Iterable<Integer> nearbyIds, long nowMs, long holdMs) {
        java.util.Set<Integer> present = new java.util.HashSet<>();
        for (Integer id : nearbyIds) present.add(id);
        firstSeenMs.keySet().retainAll(present);

        boolean tripped = false;
        for (Integer id : present) {
            long since = firstSeenMs.computeIfAbsent(id, k -> nowMs);
            if (nowMs - since >= holdMs) tripped = true;
        }
        return tripped;
    }

    public void reset() {
        firstSeenMs.clear();
    }
}
