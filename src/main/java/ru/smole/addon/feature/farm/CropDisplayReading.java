package ru.smole.addon.feature.farm;

/**
 * One reading off a crop's own {@code text_display}: what it makes now, what it would make one
 * level higher, and what that level costs.
 *
 * <p>A plain class rather than a record because it is written to disk by Gson.
 */
public final class CropDisplayReading {

    public String crop;
    public int level;
    public int maxLevel;
    public double income;

    /** Income at the next level; null on a maxed crop, whose display omits the line. */
    public Double nextIncome;

    /** Price of the next level; null on a maxed crop. */
    public Double levelCost;

    public long seenAt;

    public CropDisplayReading() {
    }

    public CropDisplayReading(String crop, int level, int maxLevel, double income,
                              Double nextIncome, Double levelCost, long seenAt) {
        this.crop = crop;
        this.level = level;
        this.maxLevel = maxLevel;
        this.income = income;
        this.nextIncome = nextIncome;
        this.levelCost = levelCost;
        this.seenAt = seenAt;
    }

    /** True when there is no level left to buy — by the counter or by the missing lines. */
    public boolean maxed() {
        return level >= maxLevel || nextIncome == null || levelCost == null;
    }
}
