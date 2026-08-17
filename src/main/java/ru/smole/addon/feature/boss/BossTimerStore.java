package ru.smole.addon.feature.boss;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import ru.smole.addon.feature.boss.BossReading;

/**
 * Per-boss respawn state driven purely by hologram countdowns.
 *
 * <p>The server tells us nothing once a boss is up — its hologram simply goes away — so an entry
 * lives exactly as long as its countdown does and is dropped when it runs out (optionally after a
 * grace period, so the spawn can be seen on the HUD for a moment).
 *
 * <p>Timestamps are absolute epoch millis so a countdown survives a relog. No Minecraft types here
 * on purpose — the whole state machine is unit tested.
 */
public final class BossTimerStore {

    /** Readings jittering by less than this keep the previous spawn stamp, so alerts fire once. */
    private static final long SPAWN_STABILITY_MS = 5_000L;

    /** A spawn older than this is not announced — it happened while we were away. */
    private static final long SPAWN_ANNOUNCE_WINDOW_MS = 60_000L;

    /** One chat-worthy moment: {@code remainingSeconds == 0} means the boss is up now. */
    public record Alert(String boss, long remainingSeconds) {
    }

    public static final class Entry {
        public String boss;
        public long spawnAt;
        public long updatedAt;
        /** Alerts already sent for the current respawn cycle; not persisted. */
        public transient boolean leadAlerted;
        public transient boolean spawnAlerted;

        public Entry() {
        }

        Entry(String boss, long spawnAt, long updatedAt) {
            this.boss = boss;
            this.spawnAt = spawnAt;
            this.updatedAt = updatedAt;
        }

        public long remainingSeconds(long now) {
            return Math.max(0, (spawnAt - now + 999) / 1000);
        }

        public boolean spawned(long now) {
            return now >= spawnAt;
        }
    }

    private final Map<String, Entry> entries = new LinkedHashMap<>();
    private boolean dirty;

    /**
     * @return true when this told us something new — a boss we had not seen or a different respawn
     * cycle. Repeated readings of a running countdown return false.
     */
    public synchronized boolean applyReading(String boss, long remainingSeconds, long now) {
        if (boss == null || boss.isEmpty() || remainingSeconds < 0) return false;

        boolean known = entries.containsKey(boss);
        Entry entry = entries.computeIfAbsent(boss, key -> new Entry(key, 0, now));
        long previousSpawnAt = entry.spawnAt;
        long spawnAt = now + remainingSeconds * 1000L;

        // Every reading recomputes `now + remaining`, so the stamp wobbles by up to a second.
        // Keeping the old one within the jitter window stops that from re-arming the alerts.
        boolean sameCycle = known && Math.abs(previousSpawnAt - spawnAt) <= SPAWN_STABILITY_MS;
        if (sameCycle) spawnAt = previousSpawnAt;

        entry.spawnAt = spawnAt;
        entry.updatedAt = now;
        dirty = true;

        if (!sameCycle) {
            entry.leadAlerted = false;
            entry.spawnAlerted = false;
        }

        return !known || previousSpawnAt != spawnAt;
    }

    /**
     * Applies a whole scan at once, collapsing repeated sightings of the same boss.
     *
     * <p>A boss can be visible on more than one hologram at a time — a second, stale one reading
     * {@code 00:00:00} next to the live one. Taking them one by one made the stored countdown flip
     * between the two every scan. The reading closest to the countdown we are already tracking
     * wins, so once locked onto the live hologram we stay on it; with no history the longer
     * countdown wins, since a zero next to a running timer is the stale one.
     *
     * @return names of bosses whose timer actually moved
     */
    public synchronized List<String> applyReadings(Collection<BossReading> readings, long now) {
        Map<String, Long> chosen = new LinkedHashMap<>();

        for (BossReading reading : readings) {
            if (reading == null || reading.boss() == null || reading.boss().isEmpty()) continue;
            if (reading.remainingSeconds() < 0) continue;

            Long current = chosen.get(reading.boss());
            chosen.put(reading.boss(), current == null
                ? reading.remainingSeconds()
                : pickClosestToHistory(reading.boss(), current, reading.remainingSeconds(), now));
        }

        List<String> changed = new ArrayList<>();
        chosen.forEach((boss, remaining) -> {
            if (applyReading(boss, remaining, now)) changed.add(boss);
        });

        return changed;
    }

    private long pickClosestToHistory(String boss, long first, long second, long now) {
        Entry entry = entries.get(boss);

        if (entry != null && entry.spawnAt > now) {
            long firstDrift = Math.abs(entry.spawnAt - (now + first * 1000L));
            long secondDrift = Math.abs(entry.spawnAt - (now + second * 1000L));
            return firstDrift <= secondDrift ? first : second;
        }

        return Math.max(first, second);
    }

    /** Tracked bosses, soonest spawn first — the order the HUD lists them in. */
    public synchronized List<Entry> snapshot(long now) {
        List<Entry> list = new ArrayList<>(entries.values());

        list.sort(Comparator
            .comparingLong((Entry entry) -> entry.spawnAt)
            .thenComparing(entry -> entry.boss));

        return list;
    }

    /**
     * Drops bosses whose countdown ran out {@code holdMillis} ago. With no grace period an entry
     * disappears the moment its timer hits zero, the way the hologram itself does.
     */
    public synchronized int prune(long now, long holdMillis) {
        int before = entries.size();

        entries.values().removeIf(entry -> now - entry.spawnAt >= holdMillis);

        int removed = before - entries.size();
        if (removed > 0) dirty = true;
        return removed;
    }

    /**
     * Alerts owed right now: the warning {@code leadMillis} before a spawn and the spawn itself,
     * each at most once per respawn cycle. Calling this marks them sent.
     *
     * <p>The flags live on the entry rather than on the spawn stamp, so a hologram that keeps
     * rewriting the stamp cannot re-arm an alert that already fired.
     */
    public synchronized List<Alert> pollAlerts(long now, long leadMillis) {
        List<Alert> alerts = new ArrayList<>();

        for (Entry entry : entries.values()) {
            if (entry.spawnAt <= 0) continue;

            if (entry.spawned(now)) {
                if (entry.spawnAlerted) continue;

                entry.spawnAlerted = true;
                entry.leadAlerted = true;

                // Restoring an old file must not announce spawns that happened while we were away.
                if (now - entry.spawnAt <= SPAWN_ANNOUNCE_WINDOW_MS) alerts.add(new Alert(entry.boss, 0));
                continue;
            }

            if (entry.leadAlerted || entry.spawnAt - now > leadMillis) continue;

            entry.leadAlerted = true;
            alerts.add(new Alert(entry.boss, entry.remainingSeconds(now)));
        }

        return alerts;
    }

    public synchronized Entry get(String boss) {
        return entries.get(boss);
    }

    public synchronized int size() {
        return entries.size();
    }

    public synchronized void clear() {
        if (entries.isEmpty()) return;

        entries.clear();
        dirty = true;
    }

    public synchronized List<Entry> export() {
        return new ArrayList<>(entries.values());
    }

    /** Replaces the state wholesale — used when loading the save file. */
    public synchronized void replaceAll(List<Entry> loaded) {
        entries.clear();

        if (loaded != null) {
            for (Entry entry : loaded) {
                if (entry == null || entry.boss == null || entry.boss.isEmpty()) continue;
                entries.put(entry.boss, entry);
            }
        }

        dirty = false;
    }

    public synchronized boolean isDirty() {
        return dirty;
    }

    public synchronized void markSaved() {
        dirty = false;
    }
}
