package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins why silent rotation must quantise against the last SENT angle, not the player's.
 *
 * <p>In Client mode the two are the same thing: the miner writes the player, so next
 * frame's origin is last frame's output. In Silent nothing writes the player, and an origin
 * read from it is frozen for the whole run — the head would round the same delta forever
 * and never arrive. See {@code HeadDriver.applyFrame}.
 */
class GcdQuantizerFrozenOriginTest {

    private static final float GCD = 0.15f;

    @Test
    @DisplayName("walking the origin forward converges on the target")
    void movingOriginArrives() {
        // quantise rounds the DELTA onto the lattice: rint(0.4 / 0.15) = 3 steps = 0.45
        // per frame. Two hundred frames of that is 90 degrees of travel.
        float origin = 0f;
        for (int frame = 0; frame < 200; frame++) {
            origin = GcdQuantizer.quantise(origin, origin + 0.4f, GCD);
        }
        assertEquals(90f, origin, 1f);
    }

    @Test
    @DisplayName("a frozen origin quantises to the same angle every frame — the head never moves")
    void frozenOriginStalls() {
        float frozen = 0f;
        float first = GcdQuantizer.quantise(frozen, frozen + 0.4f, GCD);
        float tenth = first;
        for (int frame = 0; frame < 10; frame++) {
            tenth = GcdQuantizer.quantise(frozen, frozen + 0.4f, GCD);
        }

        // Ten frames in, the head is still exactly one step from where it started: the
        // origin never moved, so every frame re-rounds the same 0.4 and emits the same
        // 0.45. This is what reading mc.player.getYRot() in Silent would do.
        assertEquals(first, tenth, 1e-6);
        assertEquals(0.45f, tenth, 1e-6);
    }
}
