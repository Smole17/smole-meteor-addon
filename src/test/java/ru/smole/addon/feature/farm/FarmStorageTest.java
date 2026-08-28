package ru.smole.addon.feature.farm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FarmStorageTest {

    @TempDir
    Path directory;

    @Test
    void survives_a_round_trip() throws Exception {
        File file = directory.resolve("farm.json").toFile();

        FarmStore saved = new FarmStore();
        saved.putDisplay(new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L));
        saved.putMenu(new CropMenuReading("Тыква", 1, 100, 0, 5, 0.0, 600, 0.30, 780.0, 1e9, 10, 1_000L));
        saved.putDisplay(new CropDisplayReading("Пшеница", 100, 100, 287_850, null, null, 2_000L));

        FarmStorage.save(saved, file);
        assertFalse(saved.isDirty());
        assertTrue(Files.size(file.toPath()) > 0);

        FarmStore loaded = new FarmStore();
        FarmStorage.load(loaded, file);

        assertEquals(2, loaded.snapshot().size());

        CropState pumpkin = loaded.snapshot().getFirst();
        assertEquals("Тыква", pumpkin.crop);
        assertEquals(150_820_000.0, pumpkin.display.levelCost);
        assertEquals(10, pumpkin.menu.requiredLevel);

        CropState wheat = loaded.snapshot().get(1);
        assertNull(wheat.display.nextIncome);
        assertNull(wheat.menu);
    }

    @Test
    void a_missing_file_leaves_the_store_alone() {
        FarmStore store = new FarmStore();
        store.putDisplay(new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L));

        FarmStorage.load(store, directory.resolve("nothing-here.json").toFile());

        assertEquals(1, store.snapshot().size());
    }

    @Test
    void a_corrupt_file_does_not_throw() throws Exception {
        File file = directory.resolve("farm.json").toFile();
        Files.writeString(file.toPath(), "{ this is not json");

        FarmStore store = new FarmStore();
        FarmStorage.load(store, file);

        assertTrue(store.snapshot().isEmpty());
    }
}
