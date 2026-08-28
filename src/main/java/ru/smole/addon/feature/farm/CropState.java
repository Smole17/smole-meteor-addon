package ru.smole.addon.feature.farm;

/**
 * Everything known about one crop: its display reading, its menu reading, or only one of the two.
 * Each carries its own timestamp, because the crops are scattered and the menu is read only when
 * it is open, so the two halves are almost never the same age.
 *
 * <p>A plain class rather than a record because it is written to disk by Gson.
 */
public final class CropState {

    public String crop;
    public CropDisplayReading display;
    public CropMenuReading menu;

    public CropState() {
    }

    public CropState(String crop) {
        this.crop = crop;
    }
}
