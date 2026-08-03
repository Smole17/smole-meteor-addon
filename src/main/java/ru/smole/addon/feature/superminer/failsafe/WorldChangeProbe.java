package ru.smole.addon.feature.superminer.failsafe;

/**
 * Whether the world under us is the one we were in a moment ago.
 *
 * <p>The layer's world signal used to be Meteor's {@code GameJoinedEvent} alone,
 * which fires on the full login handshake. A move between two worlds of the
 * <em>same</em> server does not send one — it sends a respawn — so a warp to a jail
 * world, a Multiverse hop or a nether portal tripped nothing at all. Comparing the
 * client's own world key each tick catches every one of them regardless of which
 * packet carried it, and CraftBukkit gives each extra world its own key, so this is
 * not limited to the three vanilla dimensions.
 *
 * <p>The key is held as an opaque string precisely so this class stays pure and
 * testable; the caller stringifies {@code mc.world.getRegistryKey()}.
 */
public final class WorldChangeProbe {

    public enum Verdict {
        /** The observation that primed the probe. Not an intervention. */
        FIRST,
        SAME,
        CHANGED
    }

    private String key;

    /**
     * @param worldKey the current world's key; null or blank is ignored outright —
     *                 state untouched, {@link Verdict#SAME} returned. {@code mc.world}
     *                 is briefly null around a disconnect, and recording that as the
     *                 current key would make the first tick back in the same world
     *                 read as a change.
     */
    public Verdict observe(String worldKey) {
        if (worldKey == null || worldKey.isBlank()) return Verdict.SAME;
        if (key == null) {
            key = worldKey;
            return Verdict.FIRST;
        }
        if (key.equals(worldKey)) return Verdict.SAME;
        key = worldKey;
        return Verdict.CHANGED;
    }

    /** The last world key observed, or null before the first sighting. */
    public String current() {
        return key;
    }

    public void reset() {
        key = null;
    }
}
