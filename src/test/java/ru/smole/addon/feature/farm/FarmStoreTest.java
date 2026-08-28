package ru.smole.addon.feature.farm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class FarmStoreTest {

    @Test
    void keeps_both_readings_of_one_crop_side_by_side() {
        FarmStore store = new FarmStore();
        store.putDisplay(new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L));
        store.putMenu(new CropMenuReading("Тыква", 1, 100, 0, 5, 0.0, 600, 0.30, 780.0, 1e9, 10, 1_000L));

        List<CropState> states = store.snapshot();

        assertEquals(1, states.size());
        assertEquals("Тыква", states.getFirst().crop);
        assertEquals(600.0, states.getFirst().display.income);
        assertEquals(5, states.getFirst().menu.maxTier);
    }

    @Test
    void the_newest_reading_of_a_kind_wins() {
        FarmStore store = new FarmStore();
        store.putDisplay(new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L));
        store.putDisplay(new CropDisplayReading("Тыква", 2, 100, 1_800, 4_000.0, 300_000_000.0, 2_000L));

        assertEquals(1, store.snapshot().size());
        assertEquals(2, store.snapshot().getFirst().display.level);
    }

    /**
     * A level's gain comes off the display and a tier's off the menu. If one of them counted the
     * boost and the other did not, every ranking mixing the two would be meaningless — so the
     * disagreement is surfaced rather than averaged away.
     */
    @Test
    void reports_crops_whose_two_sources_disagree_about_income() {
        FarmStore store = new FarmStore();
        store.putDisplay(new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L));
        store.putMenu(new CropMenuReading("Тыква", 1, 100, 0, 5, 0.0, 900, 0.30, 1_170.0, 1e9, 10, 1_000L));

        assertEquals(List.of("Тыква"), store.incomeDivergence());
    }

    @Test
    void tolerates_rounding_between_the_two_sources() {
        FarmStore store = new FarmStore();
        store.putDisplay(new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L));
        store.putMenu(new CropMenuReading("Тыква", 1, 100, 0, 5, 0.0, 602, 0.30, 780.0, 1e9, 10, 1_000L));

        assertTrue(store.incomeDivergence().isEmpty());
    }

    @Test
    void tracks_whether_there_is_anything_to_save() {
        FarmStore store = new FarmStore();
        assertFalse(store.isDirty());

        store.putDisplay(new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L));
        assertTrue(store.isDirty());

        store.markSaved();
        assertFalse(store.isDirty());
    }

    /** The balance is never written to disk, so reading one leaves nothing to save. */
    @Test
    void an_account_reading_does_not_make_the_store_dirty() {
        FarmStore store = new FarmStore();
        store.putAccount(new AccountReading(5.09e9, 20.53e6, 1_000L));

        assertFalse(store.isDirty());
        assertEquals(5.09e9, store.account().balance());
    }

    @Test
    void replaces_everything_on_load() {
        FarmStore store = new FarmStore();
        store.putDisplay(new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L));

        CropState loaded = new CropState("Пшеница");
        loaded.display = new CropDisplayReading("Пшеница", 100, 100, 287_850, null, null, 500L);
        store.replaceAll(List.of(loaded));

        assertEquals(1, store.snapshot().size());
        assertEquals("Пшеница", store.snapshot().getFirst().crop);
        assertFalse(store.isDirty());
    }
}
