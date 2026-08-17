package ru.smole.addon.feature.boss;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonSyntaxException;
import com.google.gson.reflect.TypeToken;

import meteordevelopment.meteorclient.MeteorClient;
import ru.smole.addon.SmoleAddon;

/**
 * Reads and writes the hologram boss timers as JSON so a countdown survives a relog. Spawn stamps
 * are absolute, so nothing has to be adjusted on load — timers that ran out meanwhile are dropped
 * by the module's first prune.
 */
public final class BossTimerStorage {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type ENTRY_LIST = new TypeToken<List<BossTimerStore.Entry>>() {
    }.getType();

    private BossTimerStorage() {
    }

    public static File defaultFile() {
        return new File(new File(MeteorClient.FOLDER, "smole"), "boss-timers.json");
    }

    public static void load(BossTimerStore store, File file) {
        if (file == null || !file.isFile()) return;

        try (Reader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            List<BossTimerStore.Entry> entries = GSON.fromJson(reader, ENTRY_LIST);
            store.replaceAll(entries);
        } catch (IOException | JsonSyntaxException e) {
            SmoleAddon.LOG.warn("Failed to load boss timers from {}", file, e);
        }
    }

    public static void save(BossTimerStore store, File file) {
        if (file == null) return;

        try {
            File parent = file.getParentFile();
            if (parent != null) Files.createDirectories(parent.toPath());

            try (Writer writer = Files.newBufferedWriter(file.toPath(), StandardCharsets.UTF_8)) {
                GSON.toJson(store.export(), ENTRY_LIST, writer);
            }

            store.markSaved();
        } catch (IOException e) {
            SmoleAddon.LOG.warn("Failed to save boss timers to {}", file, e);
        }
    }
}
