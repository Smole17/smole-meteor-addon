package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WalkTargetExclusionsTest {

    @Test
    void freshly_excluded_id_is_excluded() {
        WalkTargetExclusions exclusions = new WalkTargetExclusions(5);
        exclusions.exclude(42L);

        assertTrue(exclusions.isExcluded(42L));
        assertFalse(exclusions.isExcluded(43L));
    }

    @Test
    void exclusion_expires_after_ttl_ticks() {
        WalkTargetExclusions exclusions = new WalkTargetExclusions(3);
        exclusions.exclude(42L);

        exclusions.tick();
        assertTrue(exclusions.isExcluded(42L));
        exclusions.tick();
        assertTrue(exclusions.isExcluded(42L));
        exclusions.tick();
        assertFalse(exclusions.isExcluded(42L));
    }

    @Test
    void re_excluding_resets_ttl() {
        WalkTargetExclusions exclusions = new WalkTargetExclusions(3);
        exclusions.exclude(42L);

        exclusions.tick();
        exclusions.tick();
        exclusions.exclude(42L);
        exclusions.tick();
        exclusions.tick();

        assertTrue(exclusions.isExcluded(42L));
        exclusions.tick();
        assertFalse(exclusions.isExcluded(42L));
    }

    @Test
    void ids_expire_independently() {
        WalkTargetExclusions exclusions = new WalkTargetExclusions(2);
        exclusions.exclude(1L);
        exclusions.tick();
        exclusions.exclude(2L);
        exclusions.tick();

        assertFalse(exclusions.isExcluded(1L));
        assertTrue(exclusions.isExcluded(2L));
    }

    @Test
    void clear_removes_all_exclusions() {
        WalkTargetExclusions exclusions = new WalkTargetExclusions(10);
        exclusions.exclude(1L);
        exclusions.exclude(2L);

        exclusions.clear();

        assertFalse(exclusions.isExcluded(1L));
        assertFalse(exclusions.isExcluded(2L));
        assertEquals(0, exclusions.size());
    }
}
