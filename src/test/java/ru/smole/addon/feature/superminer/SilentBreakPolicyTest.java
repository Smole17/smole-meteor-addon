package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The gate in front of the silent breaker, kept out of the class that talks to Minecraft.
 *
 * <p>It mirrors {@code Minecraft.continueAttack}: drive while there is something to break,
 * and otherwise send the abort exactly once — the ABORT_DESTROY_BLOCK vanilla sends when
 * the attack key comes up mid-grind. Sending it when nothing is in flight would be a packet
 * the server discards and a line in Grim's log for no gain.
 */
class SilentBreakPolicyTest {

    @Test
    @DisplayName("a wanted target under an open gate is driven")
    void breakingDrivesTheGameMode() {
        assertEquals(SilentBreakPolicy.Action.DRIVE,
            SilentBreakPolicy.decide(true, true, false));
        assertEquals(SilentBreakPolicy.Action.DRIVE,
            SilentBreakPolicy.decide(true, true, true));
    }

    @Test
    @DisplayName("a closed gate mid-grind aborts, the way releasing the key does")
    void closingTheGateAbortsTheGrind() {
        assertEquals(SilentBreakPolicy.Action.ABORT,
            SilentBreakPolicy.decide(false, true, true));
        assertEquals(SilentBreakPolicy.Action.ABORT,
            SilentBreakPolicy.decide(true, false, true));
    }

    @Test
    @DisplayName("nothing in flight means nothing to abort")
    void idleStaysSilent() {
        assertEquals(SilentBreakPolicy.Action.IDLE,
            SilentBreakPolicy.decide(false, true, false));
        assertEquals(SilentBreakPolicy.Action.IDLE,
            SilentBreakPolicy.decide(true, false, false));
        assertEquals(SilentBreakPolicy.Action.IDLE,
            SilentBreakPolicy.decide(false, false, false));
    }
}
