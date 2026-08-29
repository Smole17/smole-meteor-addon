package ru.smole.addon.feature.superminer;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins the "why is the sweep not breaking anything" classifier. Every constant
 * here mirrors a branch read out of 1.21.11 {@code MinecraftClient} bytecode —
 * see {@link BreakGatePolicy} for the citations.
 */
class BreakGatePolicyTest {

    /** The everything-is-fine baseline: mining should be in progress. */
    private static BreakBlocker classify(boolean paused, boolean whitelist, boolean latched,
                                         boolean cursorLocked, boolean usingItem,
                                         boolean piercing, boolean blockTarget) {
        return BreakGatePolicy.classify(paused, whitelist, false, false, latched, cursorLocked,
            usingItem, piercing, blockTarget);
    }

    /** As above, with the floor release — the gate that keeps a braked descent braked. */
    private static BreakBlocker classifyFloor(boolean paused, boolean whitelist, boolean floor,
                                              boolean latched) {
        return BreakGatePolicy.classify(paused, whitelist, floor, false, latched, true, false, false, true);
    }

    @Test
    @DisplayName("a floor block the brakes refuse releases the key")
    void refusedFloorBlockReportsFloor() {
        // The crosshair rests on a block the selectors already refused — in the reported
        // case the one under the player's own feet, crossed in passing by a sweep whose
        // endpoints were both legal. The key is held CONTINUOUSLY and vanilla breaks
        // whatever is under it, so without this the depth cap could be fully engaged
        // (`c100%`) while the sweep dug the player down anyway.
        assertEquals(BreakBlocker.FLOOR, classifyFloor(false, false, true, false));
    }

    @Test
    @DisplayName("the floor release ranks with our other key-up reasons")
    void floorReleaseRanksAmongOwnReleases() {
        // Press-site order: !paused && !whitelist && !floor && !latched. Whitelist is
        // tested first because an un-whitelisted block is refused whatever its height,
        // and the latch after because a released key makes the latch moot.
        assertEquals(BreakBlocker.PAUSED, classifyFloor(true, true, true, true));
        assertEquals(BreakBlocker.WHITELIST, classifyFloor(false, true, true, true));
        assertEquals(BreakBlocker.FLOOR, classifyFloor(false, false, true, true));
        assertEquals(BreakBlocker.LATCH, classifyFloor(false, false, false, true));
    }

    /** As the baseline, plus vanilla's post-break window. */
    private static BreakBlocker classifyCooling(boolean whitelist, boolean floor,
                                                boolean latched, boolean cooling) {
        return BreakGatePolicy.classify(false, whitelist, floor, false, latched,
            true, false, false, true, cooling);
    }

    @Test
    @DisplayName("vanilla's post-break window is named rather than counted as healthy")
    void postBreakWindowReportsDelay() {
        // destroyDelay is stamped to 5 on every survival break and continueDestroyBlock
        // returns early while it runs. Five ticks a block, absent from a one-shot mine and
        // half the cycle on a mine the tool grinds — and censused as `ok` until now, which
        // is why the line could account for a whole second and still not say where it went.
        assertEquals(BreakBlocker.DELAY, classifyCooling(false, false, false, true));
        assertEquals(BreakBlocker.NONE, classifyCooling(false, false, false, false));
    }

    @Test
    @DisplayName("a released tick inside the window is named by the release, not by the window")
    void releaseOutranksTheWindow() {
        // The window does not run down with the key up — Minecraft.continueAttack only
        // reaches continueDestroyBlock while the key is held on a block — so such a tick
        // costs the release AND still owes the five ticks. Calling it `dly` would report a
        // mandated tick where a recoverable one stands.
        assertEquals(BreakBlocker.WHITELIST, classifyCooling(true, false, false, true));
        assertEquals(BreakBlocker.FLOOR, classifyCooling(false, true, false, true));
        assertEquals(BreakBlocker.LATCH, classifyCooling(false, false, true, true));
    }

    private static BreakBlocker healthy() {
        return classify(false, false, false, true, false, false, true);
    }

    @Test
    @DisplayName("nothing blocking -> NONE")
    void healthyGateReportsNone() {
        assertEquals(BreakBlocker.NONE, healthy());
    }

    @Test
    @DisplayName("each blocker is reported when it is the only one")
    void eachBlockerReportedAlone() {
        assertEquals(BreakBlocker.PAUSED,
            classify(true, false, false, true, false, false, true));
        assertEquals(BreakBlocker.WHITELIST,
            classify(false, true, false, true, false, false, true));
        assertEquals(BreakBlocker.LATCH,
            classify(false, false, true, true, false, false, true));
        assertEquals(BreakBlocker.CURSOR,
            classify(false, false, false, false, false, false, true));
        assertEquals(BreakBlocker.USING_ITEM,
            classify(false, false, false, true, true, false, true));
        assertEquals(BreakBlocker.PIERCING,
            classify(false, false, false, true, false, true, true));
        assertEquals(BreakBlocker.NO_BLOCK_TARGET,
            classify(false, false, false, true, false, false, false));
    }

    @Test
    @DisplayName("our own key-up reasons outrank vanilla's refusals")
    void ownReleaseOutranksVanillaRefusal() {
        // A released key makes every vanilla term moot: vanilla cannot break with
        // the key up, so reporting CURSOR here would send the next session after
        // the wrong gate.
        assertEquals(BreakBlocker.PAUSED,
            classify(true, true, true, false, true, true, false));
        assertEquals(BreakBlocker.WHITELIST,
            classify(false, true, true, false, true, true, false));
        assertEquals(BreakBlocker.LATCH,
            classify(false, false, true, false, true, true, false));
    }

    @Test
    @DisplayName("vanilla refusals are ranked in the order tick() evaluates them")
    void vanillaRefusalsRankedInEvaluationOrder() {
        // breaking = ... && attackKey.isPressed() && mouse.isCursorLocked(), so an
        // unlocked cursor short-circuits before handleBlockBreaking runs at all.
        assertEquals(BreakBlocker.CURSOR,
            classify(false, false, false, false, true, true, false));
        // handleBlockBreaking: isUsingItem() returns before the PIERCING_WEAPON check.
        assertEquals(BreakBlocker.USING_ITEM,
            classify(false, false, false, true, true, true, false));
        // ...which in turn returns before the crosshairTarget type is looked at.
        assertEquals(BreakBlocker.PIERCING,
            classify(false, false, false, true, false, true, false));
    }

    @Test
    @DisplayName("blocked() is true for every reason except NONE")
    void blockedFlagMatchesReason() {
        for (BreakBlocker b : BreakBlocker.values()) {
            assertEquals(b != BreakBlocker.NONE, b.blocked(), b.name());
        }
    }

    private static int[] counts() {
        return new int[BreakBlocker.values().length];
    }

    @Test
    @DisplayName("an all-clear census renders as a dash")
    void emptyCensusRendersDash() {
        assertEquals("-", BreakGatePolicy.census(counts()));
    }

    @Test
    @DisplayName("NONE ticks never appear in the census")
    void healthyTicksAreNotCensused() {
        int[] c = counts();
        c[BreakBlocker.NONE.ordinal()] = 1200;
        assertEquals("-", BreakGatePolicy.census(c));
    }

    @Test
    @DisplayName("the dominant blocker is rendered first")
    void censusSortsByCountDescending() {
        int[] c = counts();
        c[BreakBlocker.WHITELIST.ordinal()] = 12;
        c[BreakBlocker.LATCH.ordinal()] = 3600;
        c[BreakBlocker.CURSOR.ordinal()] = 40;
        assertEquals("latch 3600 cur 40 wl 12", BreakGatePolicy.census(c));
    }

    @Test
    @DisplayName("ties render in declaration order, so the same census is stable")
    void censusTiesBreakByDeclarationOrder() {
        int[] c = counts();
        c[BreakBlocker.USING_ITEM.ordinal()] = 5;
        c[BreakBlocker.WHITELIST.ordinal()] = 5;
        assertEquals("wl 5 use 5", BreakGatePolicy.census(c));
    }

    @Test
    @DisplayName("a malformed census array degrades to a dash, never throws")
    void censusToleratesBadInput() {
        assertEquals("-", BreakGatePolicy.census(null));
        assertEquals("-", BreakGatePolicy.census(new int[0]));
    }

    @Test
    @DisplayName("every blocker has a distinct, short diag label")
    void labelsAreDistinctAndShort() {
        for (BreakBlocker a : BreakBlocker.values()) {
            for (BreakBlocker b : BreakBlocker.values()) {
                if (a != b) {
                    org.junit.jupiter.api.Assertions.assertNotEquals(a.label(), b.label());
                }
            }
            // The diag line is already near a chat line's width; keep tokens tiny.
            org.junit.jupiter.api.Assertions.assertTrue(a.label().length() <= 5,
                a.name() + " label too long: " + a.label());
        }
    }

    // --- offenderTag: name the block, not just the gate.
    // The census says "wl 21" — every tick of the second the crosshair sat on a
    // block outside the pool — but not WHICH block, so the 2026-08-03 freeze could
    // be classified and still not explained. The whole point of this file is that
    // the log decides instead of the next session's guess; a gate that fires on a
    // block nobody can name is only half a diagnosis.

    @Test
    @DisplayName("offender renders as id plus a signed offset from the feet")
    void offenderTagRendersIdAndOffset() {
        assertEquals(" <minecraft:bedrock @ +0,-1,+0>",
            BreakGatePolicy.offenderTag("minecraft:bedrock", 0, -1, 0));
        assertEquals(" <minecraft:stone @ -2,+3,+1>",
            BreakGatePolicy.offenderTag("minecraft:stone", -2, 3, 1));
    }

    @Test
    @DisplayName("no offender recorded -> nothing appended to the line")
    void offenderTagEmptyWithoutABlock() {
        assertEquals("", BreakGatePolicy.offenderTag(null, 0, 0, 0));
    }

    // --- the type tally: which blocks to put on the list, not merely how often ---

    @Test
    @DisplayName("types render biggest-first, namespace stripped")
    void typeTallyRendersBiggestFirst() {
        Map<String, Integer> types = new LinkedHashMap<>();
        types.put("minecraft:oxidized_copper", 4);
        types.put("minecraft:dark_prismarine", 5);
        assertEquals(" {dark_prismarine 5 oxidized_copper 4}", BreakGatePolicy.typeTally(types));
    }

    @Test
    @DisplayName("ties break by name so the same tally always renders the same way")
    void typeTallyTieBreaksByName() {
        Map<String, Integer> types = new LinkedHashMap<>();
        types.put("minecraft:stone", 2);
        types.put("minecraft:andesite", 2);
        assertEquals(" {andesite 2 stone 2}", BreakGatePolicy.typeTally(types));
    }

    @Test
    @DisplayName("past three types the tail is summed rather than dropped")
    void typeTallySumsTheTail() {
        // Silent truncation would read as "these three are the problem" when the
        // palette is actually eight blocks wide — the opposite conclusion.
        Map<String, Integer> types = new LinkedHashMap<>();
        types.put("a", 9);
        types.put("b", 8);
        types.put("c", 7);
        types.put("d", 3);
        types.put("e", 1);
        assertEquals(" {a 9 b 8 c 7 +4}", BreakGatePolicy.typeTally(types));
    }

    @Test
    @DisplayName("an ungated window appends nothing")
    void typeTallyEmpty() {
        assertEquals("", BreakGatePolicy.typeTally(new LinkedHashMap<>()));
        assertEquals("", BreakGatePolicy.typeTally(null));
    }

    @Test
    @DisplayName("an id without a namespace renders as-is")
    void typeTallyKeepsBareIds() {
        Map<String, Integer> types = new LinkedHashMap<>();
        types.put("bare_id", 1);
        assertEquals(" {bare_id 1}", BreakGatePolicy.typeTally(types));
    }

    // --- STEP: the block a committed ascent carve is sparing ---

    @Test
    void the_step_a_carve_is_sparing_names_its_own_gate() {
        // The climb needs the block in front of the feet to survive, and the attack key is
        // held continuously — so a pass crossing it would break it without any decision
        // having been made. Same shape as the FLOOR release, same reason.
        assertEquals(BreakBlocker.STEP,
            BreakGatePolicy.classify(false, false, false, true, false, true, false, false, true));
    }

    @Test
    void a_whitelist_or_floor_refusal_still_outranks_the_step() {
        // Ordering is press-site order, and the step release is evaluated last of our three.
        assertEquals(BreakBlocker.WHITELIST,
            BreakGatePolicy.classify(false, true, false, true, false, true, false, false, true));
        assertEquals(BreakBlocker.FLOOR,
            BreakGatePolicy.classify(false, false, true, true, false, true, false, false, true));
    }

    @Test
    void the_step_release_outranks_every_vanilla_refusal() {
        // With our key up, vanilla's terms are moot; reporting one would point the next
        // investigation at the wrong layer.
        assertEquals(BreakBlocker.STEP,
            BreakGatePolicy.classify(false, false, false, true, true, false, true, true, false));
    }

    // --- silent: the game mode is driven directly, so the cursor grab is moot ---

    @Test
    @DisplayName("an ungrabbed cursor blocks the key-driven path and nothing else")
    void cursorGateIsClientOnly() {
        // Client: vanilla's continueAttack does nothing ungrabbed, so the miner would sweep
        // a live face breaking nothing — the failure MouseMixin exists for.
        assertEquals(BreakBlocker.CURSOR, BreakGatePolicy.classify(
            false, false, false, false, false, false, false, false, true, false, false));

        // Silent: the game mode is driven directly, so the grab has no bearing on it.
        assertEquals(BreakBlocker.NONE, BreakGatePolicy.classify(
            false, false, false, false, false, false, false, false, true, false, true));
    }

    @Test
    @DisplayName("silent does not soften any other blocker")
    void everyOtherBlockerSurvivesSilent() {
        assertEquals(BreakBlocker.PAUSED, BreakGatePolicy.classify(
            true, false, false, false, false, true, false, false, true, false, true));
        assertEquals(BreakBlocker.LATCH, BreakGatePolicy.classify(
            false, false, false, false, true, true, false, false, true, false, true));
        assertEquals(BreakBlocker.NO_BLOCK_TARGET, BreakGatePolicy.classify(
            false, false, false, false, false, true, false, false, false, false, true));
    }
}
