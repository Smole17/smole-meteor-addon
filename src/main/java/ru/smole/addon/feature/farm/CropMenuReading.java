package ru.smole.addon.feature.farm;

/**
 * One reading off a crop's entry in the "Прокачки" menu. The tier is a multiplier on the crop's
 * income — +30% a step, five steps, gated behind a crop level.
 *
 * <p>Bonuses are fractions here: the lore's "+30%" is 0.30.
 *
 * <p>A plain class rather than a record because it is written to disk by Gson.
 */
public final class CropMenuReading {

    public String crop;
    public int level;
    public int maxLevel;
    public int tier;
    public int maxTier;
    public double bonus;
    public double income;

    /** Bonus one tier up; null once the tier is maxed and the lore drops the line. */
    public Double nextBonus;

    /** Income one tier up as the lore states it; null once the tier is maxed. */
    public Double nextIncome;

    /** Price of the next tier; null once the tier is maxed. */
    public Double upgradeCost;

    /** Crop level the next tier is gated behind; null when the lore names none. */
    public Integer requiredLevel;

    public long seenAt;

    public CropMenuReading() {
    }

    public CropMenuReading(String crop, int level, int maxLevel, int tier, int maxTier,
                           double bonus, double income, Double nextBonus, Double nextIncome,
                           Double upgradeCost, Integer requiredLevel, long seenAt) {
        this.crop = crop;
        this.level = level;
        this.maxLevel = maxLevel;
        this.tier = tier;
        this.maxTier = maxTier;
        this.bonus = bonus;
        this.income = income;
        this.nextBonus = nextBonus;
        this.nextIncome = nextIncome;
        this.upgradeCost = upgradeCost;
        this.requiredLevel = requiredLevel;
        this.seenAt = seenAt;
    }

    public boolean maxed() {
        return tier >= maxTier || upgradeCost == null;
    }
}
