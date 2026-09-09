package ru.smole.addon.feature.foraging;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The profile hides the miner's block filter, so this is the only thing standing between
 * the scanner and every breakable block in range. The kind test comes first for that reason.
 */
class TreeGatePolicyTest {

    @Test
    void a_block_that_is_not_a_log_never_passes() {
        assertFalse(TreeGatePolicy.passes(null, true, false, false, false));
        assertFalse(TreeGatePolicy.passes(null, true, false, true, true));
    }

    @Test
    void a_log_of_a_disabled_kind_never_passes() {
        assertFalse(TreeGatePolicy.passes(TreeKind.OAK, false, false, false, false));
        assertFalse(TreeGatePolicy.passes(TreeKind.MUSHROOM, false, false, true, true));
    }

    @Test
    void a_blocked_key_never_passes() {
        // Blocked means a non-workable tree owns it: regenerating, done, stalled, or no axe.
        assertFalse(TreeGatePolicy.passes(TreeKind.BIRCH, true, true, false, false));
        assertFalse(TreeGatePolicy.passes(TreeKind.BIRCH, true, true, true, true));
    }

    @Test
    void with_nothing_committed_an_enabled_unblocked_log_passes() {
        assertTrue(TreeGatePolicy.passes(TreeKind.OAK, true, false, false, false));
        assertTrue(TreeGatePolicy.passes(TreeKind.DARK_OAK, true, false, false, false));
    }

    @Test
    void once_a_tree_is_committed_only_that_tree_passes() {
        assertTrue(TreeGatePolicy.passes(TreeKind.OAK, true, false, true, true));
        assertFalse(TreeGatePolicy.passes(TreeKind.OAK, true, false, true, false));
    }

    @Test
    void a_committed_key_that_is_also_blocked_does_not_pass() {
        assertFalse(TreeGatePolicy.passes(TreeKind.MUSHROOM, true, true, true, true));
    }
}
