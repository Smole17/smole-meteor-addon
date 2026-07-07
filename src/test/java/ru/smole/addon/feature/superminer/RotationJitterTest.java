package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RotationJitterTest {

    @Test
    void zero_amplitude_is_always_zero() {
        RotationJitter j = new RotationJitter(new Random(1));
        for (int i = 0; i < 500; i++) {
            j.advance(0.05);
            assertEquals(0.0, j.yawOffset(0.0), 0.0);
            assertEquals(0.0, j.pitchOffset(0.0), 0.0);
        }
    }

    @Test
    void offset_never_exceeds_amplitude() {
        RotationJitter j = new RotationJitter(new Random(42));
        double amp = 0.8;
        for (int i = 0; i < 5000; i++) {
            j.advance(0.05);
            assertTrue(Math.abs(j.yawOffset(amp)) <= amp + 1e-9,
                "yaw offset " + j.yawOffset(amp) + " exceeded amp " + amp);
            assertTrue(Math.abs(j.pitchOffset(amp)) <= amp + 1e-9,
                "pitch offset " + j.pitchOffset(amp) + " exceeded amp " + amp);
        }
    }

    @Test
    void walk_actually_moves_and_is_aperiodic() {
        RotationJitter j = new RotationJitter(new Random(7));
        double amp = 1.0;
        double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
        double prev = j.yawOffset(amp);
        int changes = 0;
        for (int i = 0; i < 300; i++) {
            j.advance(0.05);
            double v = j.yawOffset(amp);
            if (Math.abs(v - prev) > 1e-6) changes++;
            prev = v;
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        // It moves every step (not stuck) and explores a real range (not a
        // vanishing wobble), i.e. it is genuine chaotic drift, not a constant.
        assertTrue(changes > 250, "walk barely moved: " + changes + " changes");
        assertTrue(max - min > 0.3, "walk range too small: " + (max - min));
    }

    @Test
    void deterministic_for_a_given_seed() {
        RotationJitter a = new RotationJitter(new Random(99));
        RotationJitter b = new RotationJitter(new Random(99));
        for (int i = 0; i < 100; i++) {
            a.advance(0.05);
            b.advance(0.05);
            assertEquals(a.yawOffset(1.0), b.yawOffset(1.0), 0.0);
            assertEquals(a.pitchOffset(1.0), b.pitchOffset(1.0), 0.0);
        }
    }

    @Test
    void reset_recentres_the_walk() {
        RotationJitter j = new RotationJitter(new Random(3));
        for (int i = 0; i < 100; i++) j.advance(0.05);
        j.reset();
        assertEquals(0.0, j.yawOffset(1.0), 0.0);
        assertEquals(0.0, j.pitchOffset(1.0), 0.0);
    }

    @Test
    void huge_frame_gap_stays_bounded() {
        RotationJitter j = new RotationJitter(new Random(5));
        double amp = 0.5;
        for (int i = 0; i < 100; i++) {
            j.advance(10.0); // a 10-second hitch: must still be clamped
            assertTrue(Math.abs(j.yawOffset(amp)) <= amp + 1e-9);
            assertTrue(Math.abs(j.pitchOffset(amp)) <= amp + 1e-9);
        }
    }
}
