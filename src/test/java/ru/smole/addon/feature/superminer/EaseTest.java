package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EaseTest {

    @Test
    void endpoints_are_zero_and_one() {
        for (Ease e : Ease.values()) {
            assertEquals(0f, e.invoke(0f), 1e-6, e + " f(0)");
            assertEquals(1f, e.invoke(1f), 1e-6, e + " f(1)");
        }
    }

    @Test
    void stays_in_unit_range_and_non_decreasing() {
        for (Ease e : Ease.values()) {
            float prev = e.invoke(0f);
            for (int i = 1; i <= 100; i++) {
                float x = i / 100f;
                float y = e.invoke(x);
                assertTrue(y >= -1e-4 && y <= 1f + 1e-4, e + " range@" + x + "=" + y);
                assertTrue(y >= prev - 1e-4, e + " monotonic@" + x);
                prev = y;
            }
        }
    }

    @Test
    void pick_returns_a_curve() {
        Random r = new Random(1);
        for (int i = 0; i < 50; i++) assertNotNull(Ease.pick(r));
    }
}
