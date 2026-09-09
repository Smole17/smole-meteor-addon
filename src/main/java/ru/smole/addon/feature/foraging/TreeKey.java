package ru.smole.addon.feature.foraging;

/**
 * Packs a block position into one long exactly the way Minecraft's {@code BlockPos.asLong}
 * does — 26 bits of x on top, 26 of z in the middle, 12 of y at the bottom — so a key made
 * here and a key made from a {@code BlockPos} are the same number and the policies can be
 * tested without Minecraft on the classpath.
 */
public final class TreeKey {

    private static final int X_BITS = 26;
    private static final int Y_BITS = 12;
    private static final int Z_BITS = 26;
    private static final long X_MASK = (1L << X_BITS) - 1;
    private static final long Y_MASK = (1L << Y_BITS) - 1;
    private static final long Z_MASK = (1L << Z_BITS) - 1;
    private static final int Z_SHIFT = Y_BITS;
    private static final int X_SHIFT = Y_BITS + Z_BITS;

    private TreeKey() {}

    public static long pack(int x, int y, int z) {
        return ((long) x & X_MASK) << X_SHIFT | ((long) z & Z_MASK) << Z_SHIFT | ((long) y & Y_MASK);
    }

    public static int x(long key) {
        return (int) (key << (64 - X_SHIFT - X_BITS) >> (64 - X_BITS));
    }

    public static int y(long key) {
        return (int) (key << (64 - Y_BITS) >> (64 - Y_BITS));
    }

    public static int z(long key) {
        return (int) (key << (64 - Z_SHIFT - Z_BITS) >> (64 - Z_BITS));
    }

    public static long offset(long key, int dx, int dy, int dz) {
        return pack(x(key) + dx, y(key) + dy, z(key) + dz);
    }
}
