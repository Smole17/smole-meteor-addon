package ru.smole.addon.feature.farm;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** What has been read so far, one entry per crop, plus the latest look at the money panel. */
public final class FarmStore {

    /**
     * Above this the two sources are not measuring the same thing. Chosen to sit below any
     * plausible boost multiplier and above the rounding the mode does in its own display.
     */
    private static final double DIVERGENCE_TOLERANCE = 0.01;

    private final Map<String, CropState> crops = new LinkedHashMap<>();

    private AccountReading account;
    private boolean dirty;

    public void putDisplay(CropDisplayReading reading) {
        if (reading == null || reading.crop == null || reading.crop.isBlank()) return;

        state(reading.crop).display = reading;
        dirty = true;
    }

    public void putMenu(CropMenuReading reading) {
        if (reading == null || reading.crop == null || reading.crop.isBlank()) return;

        state(reading.crop).menu = reading;
        dirty = true;
    }

    /** Not persisted, so it never makes the store dirty. */
    public void putAccount(AccountReading reading) {
        this.account = reading;
    }

    public AccountReading account() {
        return account;
    }

    /**
     * The returned {@link CropState}s (and their {@code display}/{@code menu} readings) are the
     * live store objects, not copies — callers must treat them as read-only.
     */
    public List<CropState> snapshot() {
        return List.copyOf(crops.values());
    }

    /**
     * Crops whose display and menu disagree about the current income by more than the tolerance.
     *
     * <p>A level's gain is read off the display and a tier's out of the menu. The two are only
     * comparable while both count income the same way; when they stop agreeing, every ranking that
     * mixes them is wrong, and that is worth saying out loud rather than averaging away.
     */
    public List<String> incomeDivergence() {
        List<String> diverging = new ArrayList<>();

        for (CropState state : crops.values()) {
            if (state.display == null || state.menu == null) continue;

            double fromDisplay = state.display.income;
            double fromMenu = state.menu.income;
            double scale = Math.max(Math.abs(fromDisplay), Math.abs(fromMenu));

            if (scale > 0 && Math.abs(fromDisplay - fromMenu) > DIVERGENCE_TOLERANCE * scale) {
                diverging.add(state.crop);
            }
        }

        return diverging;
    }

    public boolean isDirty() {
        return dirty;
    }

    public void markSaved() {
        dirty = false;
    }

    /**
     * The returned {@link CropState}s (and their {@code display}/{@code menu} readings) are the
     * live store objects, not copies — callers must treat them as read-only.
     */
    public List<CropState> export() {
        return new ArrayList<>(crops.values());
    }

    /**
     * The load hook: must only be called right after reading the file, because it declares the
     * store equal to what is on disk by clearing the dirty flag unconditionally. Not a general
     * reset or import — a caller that needs one of those must set {@code dirty} back afterward.
     *
     * <p>A file written before the key fix can legitimately hold two forked entries for one crop
     * under different spellings — the exact corruption that fix exists to end. Colliding entries
     * are therefore merged field by field rather than one replacing the other outright, so neither
     * reading is silently dropped: the first-seen entry keeps its spelling, and for {@code
     * display}/{@code menu} independently, whichever reading is non-null survives, with the larger
     * {@code seenAt} winning when both entries carry one.
     */
    public void replaceAll(List<CropState> states) {
        crops.clear();

        if (states != null) {
            for (CropState state : states) {
                if (state == null || state.crop == null || state.crop.isBlank()) continue;

                String key = key(state.crop);
                CropState existing = crops.get(key);

                if (existing == null) {
                    state.crop = state.crop.strip();
                    crops.put(key, state);
                } else {
                    existing.display = newer(existing.display, state.display, r -> r.seenAt);
                    existing.menu = newer(existing.menu, state.menu, r -> r.seenAt);
                }
            }
        }

        dirty = false;
    }

    /** Keeps whichever of two readings is non-null, or the newer of the two when both are. */
    private static <T> T newer(T existing, T incoming, java.util.function.ToLongFunction<T> seenAt) {
        if (existing == null) return incoming;
        if (incoming == null) return existing;
        return seenAt.applyAsLong(incoming) > seenAt.applyAsLong(existing) ? incoming : existing;
    }

    private CropState state(String crop) {
        return crops.computeIfAbsent(key(crop), k -> new CropState(crop.strip()));
    }

    /**
     * Canonical map key for a crop name. Two UI surfaces (the world display and the upgrades
     * menu) style names independently, so the key normalises case and surrounding whitespace;
     * {@link CropState#crop} keeps the first-seen original spelling, since that is what the HUD
     * displays.
     */
    private static String key(String crop) {
        return crop.strip().toLowerCase(Locale.ROOT);
    }
}
