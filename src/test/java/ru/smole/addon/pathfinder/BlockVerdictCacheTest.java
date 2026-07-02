package ru.smole.addon.pathfinder;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BlockVerdictCacheTest {

    @Test
    void computes_once_per_key_and_reuses_result() {
        BlockVerdictCache cache = new BlockVerdictCache();
        AtomicInteger calls = new AtomicInteger();

        assertTrue(cache.compute(7L, () -> {
            calls.incrementAndGet();
            return true;
        }));
        assertTrue(cache.compute(7L, () -> {
            calls.incrementAndGet();
            return true;
        }));

        assertEquals(1, calls.get());
    }

    @Test
    void caches_false_results_too() {
        // A `false` verdict must be memoized, not recomputed — the walkable
        // check returning false is the common case near walls.
        BlockVerdictCache cache = new BlockVerdictCache();
        AtomicInteger calls = new AtomicInteger();

        assertFalse(cache.compute(3L, () -> {
            calls.incrementAndGet();
            return false;
        }));
        assertFalse(cache.compute(3L, () -> {
            calls.incrementAndGet();
            return false;
        }));

        assertEquals(1, calls.get());
    }

    @Test
    void distinct_keys_compute_independently() {
        BlockVerdictCache cache = new BlockVerdictCache();
        AtomicInteger calls = new AtomicInteger();

        cache.compute(1L, () -> { calls.incrementAndGet(); return true; });
        cache.compute(2L, () -> { calls.incrementAndGet(); return false; });

        assertEquals(2, calls.get());
    }

    @Test
    void clear_forces_recompute() {
        BlockVerdictCache cache = new BlockVerdictCache();
        AtomicInteger calls = new AtomicInteger();

        cache.compute(5L, () -> { calls.incrementAndGet(); return true; });
        cache.clear();
        cache.compute(5L, () -> { calls.incrementAndGet(); return true; });

        assertEquals(2, calls.get());
    }
}
