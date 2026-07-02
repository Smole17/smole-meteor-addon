package ru.smole.addon.feature.superminer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

class TurnWanderTest {

    private static TurnWander wander(long seed) {
        return new TurnWander(new Random(seed));
    }

    @Test
    void zeroAmplitude_isSilent() {
        TurnWander w = wander(1);
        for (long t = 0; t < 2000; t += 50) {
            float[] o = w.offset(t, 0.5f, 20f, 0f);
            assertEquals(0f, o[0], 0f);
            assertEquals(0f, o[1], 0f);
        }
    }

    @Test
    void endpointsAreSilent() {
        TurnWander w = wander(2);
        float[] atStart = w.offset(0L, 0f, 20f, 0.8f);
        float[] atEnd = w.offset(100L, 1f, 20f, 0.8f);
        // t=0: sin(0)=0 exactly; t=1: sin(pi)~1.2e-16, so allow tiny slack.
        assertTrue(Math.abs(atStart[0]) <= 1e-4f && Math.abs(atStart[1]) <= 1e-4f);
        assertTrue(Math.abs(atEnd[0]) <= 1e-4f && Math.abs(atEnd[1]) <= 1e-4f);
    }

    @Test
    void deadZoneIsSilent() {
        TurnWander w = wander(3);
        // remaining <= 2.5 -> attenuation 0, even mid-turn.
        for (long t = 0; t < 1000; t += 50) {
            float[] o = w.offset(t, 0.5f, 2.5f, 0.8f);
            assertEquals(0f, o[0], 0f);
            assertEquals(0f, o[1], 0f);
        }
    }

    @Test
    void midTurn_isNonzero() {
        TurnWander w = wander(4);
        boolean anyNonzero = false;
        for (long t = 20; t <= 600; t += 20) {
            float[] o = w.offset(t, 0.5f, 20f, 0.8f);
            if (Math.abs(o[0]) > 1e-4f || Math.abs(o[1]) > 1e-4f) { anyNonzero = true; break; }
        }
        assertTrue(anyNonzero, "wander should move mid-turn");
    }

    @Test
    void boundedByAmplitude() {
        TurnWander w = wander(5);
        float amp = 0.8f;
        for (long t = 0; t <= 3000; t += 7) {
            float tt = (t % 1000) / 1000f; // sweep t across 0..1
            float[] o = w.offset(t, tt, 20f, amp);
            assertTrue(Math.abs(o[0]) <= amp + 1e-4f, "dYaw within amplitude");
            assertTrue(Math.abs(o[1]) <= amp + 1e-4f, "dPitch within amplitude");
        }
    }

    @Test
    void advancingTime_wanders() {
        TurnWander w = wander(6);
        float[] a = w.offset(100L, 0.5f, 20f, 0.8f);
        float[] b = w.offset(400L, 0.5f, 20f, 0.8f);
        assertTrue(Math.abs(a[0] - b[0]) > 1e-4f || Math.abs(a[1] - b[1]) > 1e-4f,
            "same t/remaining, later time -> different offset");
    }

    @Test
    void newGlide_changesSequence() {
        TurnWander w = wander(7);
        float[] first = w.offset(100L, 0.5f, 20f, 0.8f);
        w.newGlide();
        float[] second = w.offset(100L, 0.5f, 20f, 0.8f);
        assertTrue(Math.abs(first[0] - second[0]) > 1e-4f || Math.abs(first[1] - second[1]) > 1e-4f,
            "new glide reseeds phases -> different wander");
    }
}
