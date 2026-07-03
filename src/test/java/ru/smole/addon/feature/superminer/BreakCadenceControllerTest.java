package ru.smole.addon.feature.superminer;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Random;

import org.junit.jupiter.api.Test;

class BreakCadenceControllerTest {

    private static final long A = 100L;
    private static final long B = 200L;

    /** Fixed delays (min == max) so tests are deterministic regardless of Random. */
    private static BreakCadenceController.Config cfg(boolean humanize, int reaction, int pause, int airWait) {
        return new BreakCadenceController.Config(humanize, reaction, reaction, pause, pause, 5, airWait);
    }

    private static BreakCadenceController controller() {
        return new BreakCadenceController(new Random(1));
    }

    @Test
    void multiTickGrounded_holdsContinuously() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(false, 0, 0, 12);
        for (int i = 0; i < 20; i++) {
            assertEquals(BreakAction.HOLD, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, false));
        }
    }

    @Test
    void instantGrounded_tapsOnceThenSettles() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(false, 0, 0, 12);
        assertEquals(BreakAction.TAP, c.tick(cfg, A, BreakTier.INSTANT_GROUND_ONLY, true, false, false));
        for (int i = 0; i < 4; i++) {
            assertEquals(BreakAction.WAIT, c.tick(cfg, A, BreakTier.INSTANT_GROUND_ONLY, true, false, false));
        }
        // settle window elapsed → re-taps if the block somehow survived
        assertEquals(BreakAction.TAP, c.tick(cfg, A, BreakTier.INSTANT_GROUND_ONLY, true, false, false));
    }

    @Test
    void reactionDelay_waitsThenEngages() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(true, 2, 0, 12); // reaction fixed 2
        assertEquals(BreakAction.WAIT, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, false));
        assertEquals(BreakAction.WAIT, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, false));
        assertEquals(BreakAction.HOLD, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, false));
    }

    @Test
    void interBlockPause_afterBreak() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(true, 0, 3, 12); // pause fixed 3
        assertEquals(BreakAction.HOLD, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, false)); // engage A
        assertEquals(BreakAction.WAIT, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, true));  // A breaks → pause
        assertEquals(BreakAction.WAIT, c.tick(cfg, BreakCadenceController.NO_TARGET, BreakTier.MULTI_TICK, true, false, false));
        assertEquals(BreakAction.WAIT, c.tick(cfg, BreakCadenceController.NO_TARGET, BreakTier.MULTI_TICK, true, false, false));
        assertEquals(BreakAction.HOLD, c.tick(cfg, B, BreakTier.MULTI_TICK, true, false, false)); // pause done → engage B
    }

    @Test
    void airbornePenalized_waitsThenHoldsOnTimeout() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(false, 0, 0, 3); // airborne wait 3
        assertEquals(BreakAction.WAIT, c.tick(cfg, A, BreakTier.MULTI_TICK, false, false, false));
        assertEquals(BreakAction.WAIT, c.tick(cfg, A, BreakTier.MULTI_TICK, false, false, false));
        assertEquals(BreakAction.WAIT, c.tick(cfg, A, BreakTier.MULTI_TICK, false, false, false));
        assertEquals(BreakAction.HOLD, c.tick(cfg, A, BreakTier.MULTI_TICK, false, false, false)); // last resort
    }

    @Test
    void airborneLands_resumesFullSpeed() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(false, 0, 0, 12);
        assertEquals(BreakAction.WAIT, c.tick(cfg, A, BreakTier.MULTI_TICK, false, false, false)); // airborne wait
        assertEquals(BreakAction.HOLD, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, false));  // landed
    }

    @Test
    void allowAirborneBreak_holdsImmediately() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(false, 0, 0, 12);
        assertEquals(BreakAction.HOLD, c.tick(cfg, A, BreakTier.MULTI_TICK, false, true, false));
    }

    @Test
    void airborneInstant_tapsImmediately() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(false, 0, 0, 12);
        assertEquals(BreakAction.TAP, c.tick(cfg, A, BreakTier.INSTANT, false, false, false));
    }

    @Test
    void noTarget_waits() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(false, 0, 0, 12);
        assertEquals(BreakAction.WAIT,
            c.tick(cfg, BreakCadenceController.NO_TARGET, BreakTier.MULTI_TICK, true, false, false));
    }

    @Test
    void humanizeFalse_noPauseAfterBreak() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(false, 0, 0, 12);
        assertEquals(BreakAction.HOLD, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, false));
        assertEquals(BreakAction.WAIT, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, true)); // broke, no pause
        assertEquals(BreakAction.HOLD, c.tick(cfg, B, BreakTier.MULTI_TICK, true, false, false)); // next block now
    }

    @Test
    void humanizeFalse_suppressesReactionDelay() {
        BreakCadenceController c = controller();
        // Nonzero reaction window (5), but humanize off → the gate must zero it out.
        BreakCadenceController.Config cfg = cfg(false, 5, 0, 12);
        assertEquals(BreakAction.HOLD, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, false));
    }

    @Test
    void humanizeFalse_suppressesInterBlockPause() {
        BreakCadenceController c = controller();
        // Nonzero pause window (5), but humanize off → no pause after a break.
        BreakCadenceController.Config cfg = cfg(false, 0, 5, 12);
        assertEquals(BreakAction.HOLD, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, false)); // engage A
        assertEquals(BreakAction.WAIT, c.tick(cfg, A, BreakTier.MULTI_TICK, true, false, true));  // A breaks, pause suppressed → single wait
        assertEquals(BreakAction.HOLD, c.tick(cfg, B, BreakTier.MULTI_TICK, true, false, false)); // next block immediately
    }

    @Test
    void offTarget_neverStartsTapOrHold() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(false, 0, 0, 0);
        // INSTANT would normally TAP at once; off-target (crosshair still
        // traveling) must WAIT instead of taping into air.
        assertEquals(BreakAction.WAIT,
            c.tick(cfg, A, BreakTier.INSTANT, true, false, false, false));
    }

    @Test
    void onTarget_engagesAfterTraveling() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(false, 0, 0, 0);
        assertEquals(BreakAction.WAIT,
            c.tick(cfg, A, BreakTier.INSTANT, true, false, false, false)); // traveling
        assertEquals(BreakAction.TAP,
            c.tick(cfg, A, BreakTier.INSTANT, true, false, false, true));  // arrived
    }

    @Test
    void sixArgOverload_behavesAsOnTarget() {
        BreakCadenceController c = controller();
        BreakCadenceController.Config cfg = cfg(false, 0, 0, 0);
        assertEquals(BreakAction.TAP, c.tick(cfg, A, BreakTier.INSTANT, true, false, false));
    }
}
