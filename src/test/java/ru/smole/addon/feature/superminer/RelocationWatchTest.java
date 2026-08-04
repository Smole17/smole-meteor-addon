package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RelocationWatchTest {

    /** Anything the watch is fed before it has an anchor is the anchor, not a move. */
    @Test
    void first_poll_never_fires() {
        RelocationWatch w = new RelocationWatch();
        assertFalse(w.poll(0, 64, 0));
    }

    @Test
    void standing_still_is_not_a_relocation() {
        RelocationWatch w = new RelocationWatch();
        w.poll(0, 64, 0);
        assertFalse(w.poll(0, 64, 0));
    }

    @Test
    void a_walking_step_is_not_a_relocation() {
        RelocationWatch w = new RelocationWatch();
        w.poll(0, 64, 0);
        // A sprint tick covers well under a block.
        assertFalse(w.poll(0.6, 64, 0));
    }

    /**
     * The bar that matters most: vanilla terminal velocity is ~3.92 blocks per tick,
     * so a long fall must never read as a teleport — the miner falls into its own
     * dig-down holes constantly.
     */
    @Test
    void terminal_velocity_fall_is_not_a_relocation() {
        RelocationWatch w = new RelocationWatch();
        w.poll(0, 200, 0);
        assertFalse(w.poll(0, 196.08, 0));
    }

    /**
     * An anti-cheat setback / lag rubber-band arrives as the same packet a teleport
     * does and carries a small displacement. Nothing about our beliefs is stale
     * after one, so it must not trigger the invalidation.
     */
    @Test
    void a_small_server_correction_is_not_a_relocation() {
        RelocationWatch w = new RelocationWatch();
        w.poll(0, 64, 0);
        w.onServerPosition();
        assertFalse(w.poll(0.4, 64, 0.3));
    }

    /**
     * The overlap that would otherwise bite: servers send position corrections at
     * exactly the moment a player is falling fast, and the miner falls into its own
     * dig-down holes all session. Downward, at fall speed, going nowhere sideways is
     * a fall however it was announced.
     */
    @Test
    void a_fast_fall_with_a_coincident_server_packet_is_not_a_relocation() {
        RelocationWatch w = new RelocationWatch();
        w.poll(0, 200, 0);
        w.onServerPosition();
        assertFalse(w.poll(0, 196.5, 0));
    }

    /** ...but the same distance UPWARD cannot be a fall, so it still counts. */
    @Test
    void a_short_upward_server_lift_is_a_relocation() {
        RelocationWatch w = new RelocationWatch();
        w.poll(0, 64, 0);
        w.onServerPosition();
        assertTrue(w.poll(0, 67.5, 0));
    }

    /** ...and neither is a drop that also throws the body sideways. */
    @Test
    void a_downward_move_with_real_horizontal_travel_is_a_relocation() {
        RelocationWatch w = new RelocationWatch();
        w.poll(0, 64, 0);
        w.onServerPosition();
        assertTrue(w.poll(3, 62, 0));
    }

    /** The reported case: the mine reset lifts the player tens of blocks, same world. */
    @Test
    void a_server_lift_onto_the_mine_roof_is_a_relocation() {
        RelocationWatch w = new RelocationWatch();
        w.poll(10, 40, 10);
        w.onServerPosition();
        assertTrue(w.poll(10, 92, 10));
    }

    /** Purely horizontal, same distance: the test must not be reading only Y. */
    @Test
    void a_sideways_server_teleport_is_a_relocation() {
        RelocationWatch w = new RelocationWatch();
        w.poll(10, 64, 10);
        w.onServerPosition();
        assertTrue(w.poll(60, 64, 10));
    }

    /**
     * The packetless backstop. A displacement no vanilla tick can produce is a
     * relocation whether or not we saw the packet that caused it — a world swap, a
     * proxy hop, or simply a packet shape we do not translate.
     */
    @Test
    void an_unexplained_jump_is_a_relocation_without_a_packet() {
        RelocationWatch w = new RelocationWatch();
        w.poll(0, 64, 0);
        assertTrue(w.poll(0, 164, 0));
    }

    /** One packet, one event: the flag must not keep firing on later ticks. */
    @Test
    void the_server_move_flag_is_consumed_by_one_poll() {
        RelocationWatch w = new RelocationWatch();
        w.poll(0, 64, 0);
        w.onServerPosition();
        assertTrue(w.poll(0, 92, 0));
        // Same size step again, no new packet, below the packetless bar.
        assertFalse(w.poll(0, 96, 0));
    }

    /**
     * A packet that arrives while the module is standing down (a screen is open, the
     * pickaxe is unequipped) is still an intervention: it is answered on the first
     * tick that polls, not dropped.
     */
    @Test
    void a_pending_flag_survives_until_the_next_poll() {
        RelocationWatch w = new RelocationWatch();
        w.poll(0, 64, 0);
        w.onServerPosition();
        w.onServerPosition();
        assertTrue(w.poll(0, 92, 0));
    }

    /** After a reset the watch has no anchor again, so the next poll only re-anchors. */
    @Test
    void reset_re_arms_the_anchor() {
        RelocationWatch w = new RelocationWatch();
        w.poll(0, 64, 0);
        w.reset();
        assertFalse(w.poll(0, 500, 0));
        assertFalse(w.poll(0, 500, 0));
    }
}
