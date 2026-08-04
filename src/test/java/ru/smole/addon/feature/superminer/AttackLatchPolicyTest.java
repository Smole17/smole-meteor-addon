package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AttackLatchPolicyTest {

    @Test
    void holds_the_key_when_vanilla_is_ready() {
        assertFalse(AttackLatchPolicy.mustReleaseAttack(0, false));
    }

    @Test
    void releases_while_a_screen_is_open() {
        // Vanilla skips handleInputEvents entirely with a screen open, so a held
        // key breaks nothing and is pure tell.
        assertTrue(AttackLatchPolicy.mustReleaseAttack(0, true));
    }

    @Test
    void releases_to_clear_the_post_screen_latch() {
        // The 10000 vanilla stamps while a screen is open. Only a tick with the
        // key UP runs handleBlockBreaking(false), which zeroes it.
        assertTrue(AttackLatchPolicy.mustReleaseAttack(10000, false));
    }

    @Test
    void releases_on_any_pending_cooldown() {
        assertTrue(AttackLatchPolicy.mustReleaseAttack(1, false));
    }

    @Test
    void a_negative_cooldown_is_not_a_latch() {
        assertFalse(AttackLatchPolicy.mustReleaseAttack(-1, false));
    }

    @Test
    void one_release_tick_is_enough_to_resume() {
        // The sequence the module must produce: screen open -> screen closed with
        // the latch still stamped -> exactly one released tick -> mining again.
        int latched = 10000;
        assertTrue(AttackLatchPolicy.mustReleaseAttack(latched, true));   // screen open
        assertTrue(AttackLatchPolicy.mustReleaseAttack(latched, false));  // first free tick
        // that released tick made vanilla run handleBlockBreaking(false) -> 0
        assertFalse(AttackLatchPolicy.mustReleaseAttack(0, false));
    }
}
