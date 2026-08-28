package ru.smole.addon.feature.farm;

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
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;

import meteordevelopment.meteorclient.MeteorClient;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Reads and writes what has been seen of each crop, so a ranking survives a relog. The crops are
 * scattered across the map and no single scan reaches them all, so a store that died with the
 * session would never hold a complete list.
 *
 * <p>The balance is deliberately not written: it moves every second, and one restored from a file
 * would be wrong the moment it was read.
 *
 * <p>Logs through its own logger rather than {@code SmoleAddon.LOG}: that class's initialiser
 * builds an {@code ItemStack}, which needs a game bootstrap and would put this file out of reach
 * of a unit test.
 */
public final class FarmStorage {

    private static final Logger LOG = LogManager.getLogger(FarmStorage.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type STATE_LIST = new TypeToken<List<CropState>>() {
    }.getType();

    private FarmStorage() {
    }

    public static File defaultFile() {
        return new File(new File(MeteorClient.FOLDER, "smole"), "farm.json");
    }

    public static void load(FarmStore store, File file) {
        if (file == null || !file.isFile()) return;

        try (Reader reader = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            List<CropState> states = GSON.fromJson(reader, STATE_LIST);
            store.replaceAll(states);
        } catch (IOException | JsonParseException e) {
            // Deliberately the supertype, not JsonSyntaxException as in the sibling
            // BossTimerStorage. Gson's declared contract for fromJson is
            // "throws JsonIOException, JsonSyntaxException", and JsonIOException is a sibling of
            // JsonSyntaxException under JsonParseException that the narrow catch would miss.
            // Decompiling the Gson version this project resolves (2.14.0) shows every failure
            // path here — including an IOException thrown by the underlying Reader — is wrapped
            // into JsonSyntaxException before it reaches this catch, so narrowing it and rerunning
            // the tests left all three passing: nothing observed reaches the branch this guards
            // against, and no test can currently tell the two catches apart.
            LOG.warn("Failed to load farm state from {}", file, e);
        }
    }

    public static void save(FarmStore store, File file) {
        if (file == null) return;

        try {
            File parent = file.getParentFile();
            if (parent != null) Files.createDirectories(parent.toPath());

            try (Writer writer = Files.newBufferedWriter(file.toPath(), StandardCharsets.UTF_8)) {
                GSON.toJson(store.export(), STATE_LIST, writer);
            }

            store.markSaved();
        } catch (IOException e) {
            LOG.warn("Failed to save farm state to {}", file, e);
        }
    }
}
