package ru.smole.addon.feature.superminer.failsafe;

import java.util.HashMap;
import java.util.Map;

/**
 * Trips when another player has been standing close for a while.
 *
 * <p>The dwell requirement is the whole point. Players walk past constantly on a
 * public server, and a failsafe that fires on proximity alone would pause the miner
 * every few minutes for nothing — which is itself a pattern. Someone who is still
 * there seconds later is watching.
 *
 * <p>Pure; the caller supplies the entity ids currently inside the radius, so the
 * distance test and the entity list stay on the Minecraft side. Friends are filtered
 * out there too and never appear here at all — which is also why a player added to
 * the friends list mid-dwell simply loses their accumulated time: they drop out of
 * the supplied list, and the {@code retainAll} below evicts them like anyone who
 * walked away.
 */
public final class ProximityProbe {

    private final Map<Integer, Long> firstSeenMs = new HashMap<>();

    /**
     * @param nearbyIds entity ids of the non-self players inside the radius this tick
     * @param holdMs    how long one of them must stay before this trips
     * @return true when at least one has been present for {@code holdMs}
     */
    public boolean tick(Iterable<Integer> nearbyIds, long nowMs, long holdMs) {
        // Anyone who left resets: the dwell must be continuous, otherwise a player
        // repeatedly walking in and out would accumulate into a trip.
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
