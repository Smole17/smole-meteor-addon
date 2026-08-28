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

    /**
     * True when there is no tier left to buy — by the counter, by the missing price, or because
     * neither {@code nextBonus} nor {@code nextIncome} is known, which leaves {@link Payback} no
     * way to compute what the next tier is even worth. {@code malformed} in {@link MenuLoreParser}
     * already refuses a next-figure that MATCHES its key and fails to parse, so this last case is
     * unreachable through a bad value today — but a REWORDED or REMOVED key does not fail to
     * parse, it simply never sets the field, and a price with no gain to divide it into is exactly
     * this defect class again: a value that failed to be known read as though it were absent, and
     * a purchase that is very much still on offer silently dropped out of the ranking instead.
     */
    public boolean maxed() {
        return tier >= maxTier || upgradeCost == null || (nextBonus == null && nextIncome == null);
    }
}
