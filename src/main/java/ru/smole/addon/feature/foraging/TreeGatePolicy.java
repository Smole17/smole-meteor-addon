package ru.smole.addon.feature.foraging;

/**
 * Whether the scanner may see a block. Only a log of an enabled kind is ever wanted —
 * the profile hides the miner's block filter and this is what replaces it — and of those,
 * none that a non-workable tree owns, and once a tree is committed, only that tree's.
 */
public final class TreeGatePolicy {

    private TreeGatePolicy() {}

    public static boolean passes(TreeKind kind, boolean kindEnabled, boolean blocked,
                                 boolean anyCommitted, boolean inCommitted) {
        if (kind == null || !kindEnabled) return false;
        if (blocked) return false;
        return !anyCommitted || inCommitted;
    }
}
