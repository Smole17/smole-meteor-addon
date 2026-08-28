package ru.smole.addon.feature.farm;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Turns what has been read into a ranking: cheapest payback first, where payback is simply what a
 * purchase costs divided by the income it adds.
 *
 * <p>No growth curve is modelled anywhere. The mode states the income after the purchase itself —
 * the bare line under a display's income, and "След. доход" in the menu — so both gains are read
 * rather than extrapolated.
 */
public final class Payback {

    private Payback() {
    }

    /** Every purchase currently on offer, cheapest payback first. Locked ones are kept and flagged. */
    public static List<Purchase> rank(List<CropState> crops) {
        List<Purchase> purchases = new ArrayList<>();

        if (crops != null) {
            for (CropState state : crops) {
                if (state == null) continue;

                addLevel(purchases, state);
                addTier(purchases, state);
            }
        }

        purchases.sort(Comparator.comparingDouble(Purchase::paybackSeconds));
        return purchases;
    }

    private static void addLevel(List<Purchase> purchases, CropState state) {
        CropDisplayReading display = state.display;
        if (display == null || display.maxed()) return;

        double gain = display.nextIncome - display.income;
        if (gain <= 0 || display.levelCost <= 0) return;

        purchases.add(new Purchase(state.crop, Purchase.Kind.LEVEL,
                "ур." + display.level + "→" + (display.level + 1),
                display.levelCost, gain, false, null, display.seenAt));
    }

    private static void addTier(List<Purchase> purchases, CropState state) {
        CropMenuReading menu = state.menu;
        if (menu == null || menu.maxed()) return;

        CropDisplayReading display = state.display;

        // Income and level must come from one snapshot: pairing a fresh income with a stale level
        // would read a crop that has just been levelled as locked against its own new income.
        boolean displayIsNewer = display != null && display.seenAt > menu.seenAt;
        double income = displayIsNewer ? display.income : menu.income;
        int level = displayIsNewer ? display.level : menu.level;

        Double gain = gain(menu, income);
        if (gain == null || gain <= 0 || menu.upgradeCost <= 0) return;

        boolean locked = menu.requiredLevel != null && level < menu.requiredLevel;

        purchases.add(new Purchase(state.crop, Purchase.Kind.TIER,
                "прок." + menu.tier + "→" + (menu.tier + 1) + "/" + menu.maxTier,
                menu.upgradeCost, gain, locked, menu.requiredLevel, menu.seenAt));
    }

    /**
     * A tier is worth a flat share of the crop's un-bonused base, so the gain is rebuilt from the
     * bonus pair and the freshest income known rather than subtracted out of the lore. The lore is
     * only refreshed when the menu is opened, while levelling at the display moves the income the
     * percentage applies to — a tier that is worth $180/s at level 1 is worth $6000/s at $26K/s
     * of income, and the untouched lore would still say $180.
     */
    private static Double gain(CropMenuReading menu, double income) {
        if (menu.nextBonus != null) return income / (1 + menu.bonus) * (menu.nextBonus - menu.bonus);

        // No bonus pair, so there is nothing to rescale nextIncome BY — nextIncome only means
        // anything relative to the lore's own income, and both come from the same read of the
        // menu. The fresher `income` argument is deliberately unused on this branch: mixing it in
        // would rescale one side of a self-consistent pair against a baseline the other side was
        // never measured from, which is not "fresher", it is wrong. The menu's own stale pair is
        // the only sound choice here.
        if (menu.nextIncome != null) return menu.nextIncome - menu.income;

        return null;
    }

    /**
     * Seconds until the balance covers the cost — zero when it already does, null when the panel
     * has not been read or is not earning.
     */
    public static Double secondsUntilAffordable(double cost, AccountReading account) {
        if (account == null || account.balance() == null) return null;
        if (account.balance() >= cost) return 0.0;

        Double income = account.incomePerSecond();
        if (income == null || income <= 0) return null;

        return (cost - account.balance()) / income;
    }
}
