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

    /**
     * The world display and the upgrades menu style crop names independently — case and
     * whitespace can differ. Guards that two differently-styled readings of the same crop land
     * on one entry rather than silently forking into two, which would drop one reading of each
     * and disable {@link FarmStore#incomeDivergence()} for it.
     */
    @Test
    void two_spellings_of_one_crop_land_on_one_entry() {
        FarmStore store = new FarmStore();
        store.putDisplay(new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L));
        store.putMenu(new CropMenuReading(" тыква ", 1, 100, 0, 5, 0.0, 600, 0.30, 780.0, 1e9, 10, 1_000L));

        List<CropState> states = store.snapshot();

        assertEquals(1, states.size());
        assertEquals(600.0, states.getFirst().display.income);
        assertEquals(5, states.getFirst().menu.maxTier);
    }

    /**
     * The stored display name is what the HUD renders, so it must stay the first-seen spelling
     * rather than the lowercased map key or whatever spelling arrived later. Also asserts the two
     * spellings land on one entry — without the key fix these fork into two, and {@code "Тыква"}
     * would still (vacuously) sort first by insertion order, so the size check is what makes this
     * test actually discriminate.
     */
    @Test
    void the_first_seen_spelling_is_kept_as_the_crop_name() {
        FarmStore store = new FarmStore();
        store.putDisplay(new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L));
        store.putMenu(new CropMenuReading(" тыква ", 1, 100, 0, 5, 0.0, 600, 0.30, 780.0, 1e9, 10, 1_000L));

        assertEquals(1, store.snapshot().size());
        assertEquals("Тыква", store.snapshot().getFirst().crop);
    }

    /**
     * This is the failure the key-normalisation fix exists to prevent: without it, two spellings
     * of the same crop would fork into separate entries, each holding only one reading, and
     * {@link FarmStore#incomeDivergence()} would never see both halves together to compare them.
     */
    @Test
    void income_divergence_is_detected_across_differently_spelled_readings() {
        FarmStore store = new FarmStore();
        store.putDisplay(new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L));
        store.putMenu(new CropMenuReading(" тыква ", 1, 100, 0, 5, 0.0, 900, 0.30, 1_170.0, 1e9, 10, 1_000L));

        assertEquals(List.of("Тыква"), store.incomeDivergence());
    }

    /**
     * {@code replaceAll} must key its entries through the same normalisation as {@code state()},
     * so a store loaded from a file written before this fix still merges with a later reading
     * of the same crop under a differently-spaced name instead of forking a second entry.
     */
    @Test
    void a_loaded_entry_with_whitespace_still_merges_with_a_later_reading() {
        FarmStore store = new FarmStore();

        CropState loaded = new CropState(" Тыква ");
        loaded.display = new CropDisplayReading(" Тыква ", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L);
        store.replaceAll(List.of(loaded));

        store.putMenu(new CropMenuReading("Тыква", 1, 100, 0, 5, 0.0, 600, 0.30, 780.0, 1e9, 10, 2_000L));

        assertEquals(1, store.snapshot().size());
        assertEquals(5, store.snapshot().getFirst().menu.maxTier);
    }

    /**
     * Reproduces the regression exactly: a save file written before the key fix can legitimately
     * hold two forked entries for one crop under different spellings, each carrying only one
     * reading. Loading it must MERGE them into one entry carrying both readings — not let the
     * second entry replace the first outright, which used to silently drop whichever reading only
     * the first entry carried and disabled divergence detection for the crop.
     */
    @Test
    void a_legacy_file_with_two_forked_entries_merges_into_one_with_both_readings() {
        FarmStore store = new FarmStore();

        CropState first = new CropState("Тыква");
        first.display = new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L);

        CropState second = new CropState(" тыква ");
        second.menu = new CropMenuReading(" тыква ", 1, 100, 0, 5, 0.0, 900, 0.30, 1_170.0, 1e9, 10, 2_000L);

        store.replaceAll(List.of(first, second));

        List<CropState> states = store.snapshot();
        assertEquals(1, states.size());
        assertEquals("Тыква", states.getFirst().crop);
        assertEquals(600.0, states.getFirst().display.income);
        assertEquals(900.0, states.getFirst().menu.income);
        assertEquals(List.of("Тыква"), store.incomeDivergence());
    }

    /**
     * When both loaded entries carry the same kind of reading, the merge must not just keep
     * whichever happened to be inserted last (that is the bug being fixed) — it must keep the one
     * with the larger {@code seenAt}, the same rule a live {@code put} follows.
     */
    @Test
    void when_both_loaded_entries_carry_the_same_kind_the_newer_seenAt_survives() {
        FarmStore store = new FarmStore();

        CropState first = new CropState("Тыква");
        first.display = new CropDisplayReading("Тыква", 2, 100, 1_800, 4_000.0, 300_000_000.0, 5_000L);

        CropState second = new CropState(" тыква ");
        second.display = new CropDisplayReading(" тыква ", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L);

        store.replaceAll(List.of(first, second));

        List<CropState> states = store.snapshot();
        assertEquals(1, states.size());
        assertEquals(2, states.getFirst().display.level);
        assertEquals(1_800.0, states.getFirst().display.income);
    }
}
