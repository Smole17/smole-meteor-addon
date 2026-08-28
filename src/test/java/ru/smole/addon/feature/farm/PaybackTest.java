package ru.smole.addon.feature.farm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class PaybackTest {

    private static CropState pumpkin() {
        CropState state = new CropState("Тыква");
        state.display = new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L);
        state.menu = new CropMenuReading("Тыква", 1, 100, 0, 5, 0.0, 600, 0.30, 780.0, 1e9, 10, 1_000L);
        return state;
    }

    /**
     * The case the whole module exists to answer: a level costs $150.82M for $1200/s, a tier costs
     * $1B for $180/s, so the level pays back in a day and a half and the tier in two months.
     */
    @Test
    void ranks_the_level_ahead_of_the_tier_for_the_pumpkin() {
        List<Purchase> ranked = Payback.rank(List.of(pumpkin()));

        assertEquals(2, ranked.size());
        assertEquals(Purchase.Kind.LEVEL, ranked.get(0).kind());
        assertEquals(Purchase.Kind.TIER, ranked.get(1).kind());

        assertEquals(150_820_000.0, ranked.get(0).cost());
        assertEquals(1_200.0, ranked.get(0).gain());
        assertEquals(125_683.3, ranked.get(0).paybackSeconds(), 0.1);

        assertEquals(1e9, ranked.get(1).cost());
        assertEquals(180.0, ranked.get(1).gain(), 1e-9);
    }

    /** The gate is read against the crop level, not against the tick the lore happens to carry. */
    @Test
    void locks_a_tier_the_crop_level_does_not_reach() {
        Purchase tier = Payback.rank(List.of(pumpkin())).get(1);

        assertTrue(tier.locked());
        assertEquals(10, tier.requiredLevel());
    }

    @Test
    void unlocks_a_tier_once_the_crop_is_high_enough() {
        CropState state = pumpkin();
        state.display = new CropDisplayReading("Тыква", 12, 100, 50_000, 60_000.0, 2e9, 2_000L);

        Purchase tier = Payback.rank(List.of(state)).stream()
                .filter(purchase -> purchase.kind() == Purchase.Kind.TIER)
                .findFirst()
                .orElseThrow();

        assertFalse(tier.locked());
    }

    /**
     * The point of rebuilding the tier's gain from the bonus pair rather than subtracting the
     * lore's own figures: the lore is only refreshed when the menu is opened, while levelling at
     * the display moves the income the percentage applies to. The stale lore below would claim
     * $180/s; against a fresh income of $26K at +30% the tier is actually worth $6000/s.
     */
    @Test
    void rebuilds_a_stale_tier_gain_from_the_fresh_income() {
        CropState state = new CropState("Тыква");
        state.menu = new CropMenuReading("Тыква", 1, 100, 1, 5, 0.30, 780, 0.60, 960.0, 1e9, 10, 1_000L);
        state.display = new CropDisplayReading("Тыква", 40, 100, 26_000, 30_000.0, 5e9, 2_000L);

        Purchase tier = Payback.rank(List.of(state)).stream()
                .filter(purchase -> purchase.kind() == Purchase.Kind.TIER)
                .findFirst()
                .orElseThrow();

        assertEquals(6_000.0, tier.gain(), 1e-6);
    }

    /** With no display newer than the menu, the rebuild lands back on the lore's own figure. */
    @Test
    void uses_the_menus_own_income_when_nothing_newer_is_known() {
        CropState state = new CropState("Тыква");
        state.menu = new CropMenuReading("Тыква", 1, 100, 0, 5, 0.0, 600, 0.30, 780.0, 1e9, 10, 2_000L);
        state.display = new CropDisplayReading("Тыква", 1, 100, 600, 1_800.0, 150_820_000.0, 1_000L);

        Purchase tier = Payback.rank(List.of(state)).stream()
                .filter(purchase -> purchase.kind() == Purchase.Kind.TIER)
                .findFirst()
                .orElseThrow();

        assertEquals(180.0, tier.gain(), 1e-9);
    }

    /** A lore that states a price and a next income but no bonus pair still ranks. */
    @Test
    void falls_back_to_subtracting_the_lore_when_there_is_no_bonus_pair() {
        CropState state = new CropState("Морковь");
        state.menu = new CropMenuReading("Морковь", 30, 100, 2, 5, 0.60, 4_000, null, 4_900.0, 2e9, 20, 1_000L);
        state.display = new CropDisplayReading("Морковь", 30, 100, 4_000, 5_000.0, 1e8, 2_000L);

        Purchase tier = Payback.rank(List.of(state)).stream()
                .filter(purchase -> purchase.kind() == Purchase.Kind.TIER)
                .findFirst()
                .orElseThrow();

        assertEquals(900.0, tier.gain(), 1e-9);
    }

    @Test
    void offers_nothing_on_a_maxed_crop() {
        CropState state = new CropState("Пшеница");
        state.display = new CropDisplayReading("Пшеница", 100, 100, 287_850, null, null, 1_000L);
        state.menu = new CropMenuReading("Пшеница", 100, 100, 5, 5, 1.50, 287_850, null, null, null, null, 1_000L);

        assertTrue(Payback.rank(List.of(state)).isEmpty());
    }

    @Test
    void drops_a_purchase_that_buys_no_income() {
        CropState state = new CropState("Свёкла");
        state.display = new CropDisplayReading("Свёкла", 3, 100, 900, 900.0, 1e6, 1_000L);

        assertTrue(Payback.rank(List.of(state)).isEmpty());
    }

    @Test
    void says_how_long_until_a_purchase_is_affordable() {
        AccountReading account = new AccountReading(5.09e9, 20.53e6, 1_000L);

        assertEquals(0.0, Payback.secondsUntilAffordable(1e9, account));
        assertEquals(238.19, Payback.secondsUntilAffordable(9.98e9, account), 0.01);
        assertNull(Payback.secondsUntilAffordable(1e9, null));
        assertNull(Payback.secondsUntilAffordable(1e10, new AccountReading(5.09e9, null, 1_000L)));
    }
}
