package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CreepProbePolicyTest {

    // ---- the body slot: unchanged behaviour, at any distance -----------------

    @Test
    void feet_level_counts_at_any_distance() {
        assertTrue(CreepProbePolicy.counts(0));
    }

    @Test
    void head_level_counts_at_any_distance() {
        assertTrue(CreepProbePolicy.counts(1));
    }

    // ---- the overhead band now belongs to the stance ------------------------

    @Test
    void overhead_mass_no_longer_drives_the_creep_at_all() {
        // CeilingStancePolicy owns closing on overhead mass, and it walks the body
        // all the way under it instead of stopping two blocks short. Two rules for
        // one question is what stopped the body here in the first place.
        assertFalse(CreepProbePolicy.counts(2));
        assertFalse(CreepProbePolicy.counts(3));
    }

    @Test
    void the_body_slot_is_exactly_what_is_left() {
        assertTrue(CreepProbePolicy.counts(CreepProbePolicy.OVERHEAD_MIN - 1));
        assertFalse(CreepProbePolicy.counts(CreepProbePolicy.OVERHEAD_MIN));
    }

    // ---- the bounds ---------------------------------------------------------

    @Test
    void above_the_worked_band_never_counts() {
        // Outside the scan band the sweep cannot work it, so walking to it buys
        // nothing.
        assertFalse(CreepProbePolicy.counts(CreepProbePolicy.PROBE_ABOVE + 1));
        assertFalse(CreepProbePolicy.counts(10));
    }

    @Test
    void below_the_feet_never_counts() {
        // The floor is StepDownPolicy's and the dig-down stance's business; a creep
        // driven by it would trundle around the rim of its own pit.
        assertFalse(CreepProbePolicy.counts(-1));
    }
}
