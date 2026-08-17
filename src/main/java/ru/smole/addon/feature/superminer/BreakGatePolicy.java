package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Why a sweeping head is breaking nothing.
 *
 * <p>"Sweep stops holding LMB and just glides over the face" is the single most
 * reported SuperMiner failure, and it has <em>nine</em> distinct causes that are
 * indistinguishable to an observer — four of them ours (the key-up reasons below),
 * five of them vanilla's. Fixing one on a hunch and shipping it has already cost a
 * session, so this classifier names the gate instead, and the diagnostics line
 * counts it.
 *
 * <p>The vanilla half is read out of 1.21.11 {@code MinecraftClient} bytecode,
 * not guessed:
 *
 * <pre>
 * handleInputEvents():
 *     handleBlockBreaking(currentScreen == null &amp;&amp; !bl
 *                         &amp;&amp; attackKey.isPressed()
 *                         &amp;&amp; mouse.isCursorLocked());   // CURSOR
 *
 * handleBlockBreaking(boolean breaking):
 *     if (!breaking) attackCooldown = 0;
 *     if (attackCooldown &gt; 0 || player.isUsingItem()) return;          // LATCH / USING_ITEM
 *     if (getStackInHand(MAIN_HAND).contains(PIERCING_WEAPON)) return;  // PIERCING
 *     if (breaking &amp;&amp; crosshairTarget instanceof BlockHitResult ...) {  // NO_BLOCK_TARGET
 *         ... updateBlockBreakingProgress(...)
 *     } else interactionManager.cancelBlockBreaking();
 * </pre>
 *
 * <p>Note {@code PIERCING_WEAPON} is a hard return: with such an item in the main
 * hand the client cannot break a block at all, however long the key is held.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes; the probes that
 * produce its inputs stay in {@code SuperMiner}.
 */
public final class BreakGatePolicy {

    private BreakGatePolicy() {}

    /**
     * As {@link #classify(boolean, boolean, boolean, boolean, boolean, boolean, boolean,
     * boolean, boolean, boolean)} with no post-break window — the reading for a mine the tool
     * one-shots, where {@code destroyDelay} is never stamped at all.
     */
    public static BreakBlocker classify(boolean breakPaused,
                                        boolean whitelistRelease,
                                        boolean floorRelease,
                                        boolean stepRelease,
                                        boolean attackLatched,
                                        boolean cursorLocked,
                                        boolean usingItem,
                                        boolean piercingWeapon,
                                        boolean blockTarget) {
        return classify(breakPaused, whitelistRelease, floorRelease, stepRelease, attackLatched,
            cursorLocked, usingItem, piercingWeapon, blockTarget, false);
    }

    /**
     * Names the first gate that stops break progress this tick, or
     * {@link BreakBlocker#NONE}.
     *
     * <p>Our own four key-up reasons are tested first on purpose: with the attack
     * key released, every vanilla term below is moot, so reporting one of those
     * would point the next investigation at the wrong layer.
     *
     * <p>The post-break window is tested LAST, for the same reason and from the other end:
     * it is the last thing vanilla evaluates ({@code continueDestroyBlock} reads
     * {@code destroyDelay} only once {@code continueAttack} has let the tick through), and a
     * tick that is both cooling and released is costing us the RELEASE — the window does not
     * run down with the key up, so naming it {@code dly} would report a mandated tick where
     * a recoverable one stands. See {@link BreakDelayPolicy}.
     *
     * @param breakPaused      {@code pause-mining-while-moving} is suppressing the key
     * @param whitelistRelease the crosshair block is not one we want to mine
     * @param floorRelease     the crosshair block is below the feet and the vertical
     *                         brakes refuse it — the scoped descent permission and the
     *                         spared footing alike ({@link BelowFeetPolicy})
     * @param stepRelease      the crosshair block is the step a committed ascent carve is
     *                         sparing ({@code AscentGovernor})
     * @param attackLatched    {@link AttackLatchPolicy#mustReleaseAttack} says hold up
     * @param cursorLocked     {@code mc.mouseHandler.isCursorLocked()}
     * @param usingItem        {@code mc.player.isUsingItem()}
     * @param piercingWeapon   main-hand stack has the {@code PIERCING_WEAPON} component
     * @param blockTarget      {@code mc.crosshairTarget} is a BLOCK hit
     * @param cooling          {@code destroyDelay > 0} — vanilla's post-break window
     */
    public static BreakBlocker classify(boolean breakPaused,
                                        boolean whitelistRelease,
                                        boolean floorRelease,
                                        boolean stepRelease,
                                        boolean attackLatched,
                                        boolean cursorLocked,
                                        boolean usingItem,
                                        boolean piercingWeapon,
                                        boolean blockTarget,
                                        boolean cooling) {
        // --- our key-up reasons, in press-site order ---
        if (breakPaused) return BreakBlocker.PAUSED;
        if (whitelistRelease) return BreakBlocker.WHITELIST;
        if (floorRelease) return BreakBlocker.FLOOR;
        if (stepRelease) return BreakBlocker.STEP;
        if (attackLatched) return BreakBlocker.LATCH;

        // --- vanilla's refusals, in tick() evaluation order ---
        if (!cursorLocked) return BreakBlocker.CURSOR;
        if (usingItem) return BreakBlocker.USING_ITEM;
        if (piercingWeapon) return BreakBlocker.PIERCING;
        if (!blockTarget) return BreakBlocker.NO_BLOCK_TARGET;

        // ...and vanilla's last one, inside continueDestroyBlock itself.
        if (cooling) return BreakBlocker.DELAY;

        return BreakBlocker.NONE;
    }

    /**
     * Renders a per-reason tick census as {@code "latch 3600 wl 12"} — the biggest
     * blocker first, so the dominant gate is the first thing read in a Discord
     * alert or a log line. {@link BreakBlocker#NONE} and zero counts are omitted;
     * an all-clear census renders as {@code "-"}.
     *
     * <p>Sorted by count descending, ties broken by declaration order so the same
     * census always renders the same way.
     *
     * @param counts tick counts indexed by {@link BreakBlocker#ordinal()}
     */
    public static String census(int[] counts) {
        BreakBlocker[] all = BreakBlocker.values();
        if (counts == null || counts.length < all.length) return "-";

        Integer[] order = new Integer[all.length];
        for (int i = 0; i < all.length; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, b) -> {
            int byCount = Integer.compare(counts[b], counts[a]);
            return byCount != 0 ? byCount : Integer.compare(a, b);
        });

        StringBuilder sb = new StringBuilder();
        for (int i : order) {
            if (!all[i].blocked() || counts[i] <= 0) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(all[i].label()).append(' ').append(counts[i]);
        }
        return sb.length() == 0 ? "-" : sb.toString();
    }

    /**
     * Names the block the whitelist gate last tripped over, as
     * {@code " <minecraft:bedrock @ +0,-1,+0>"} — the id plus a signed offset from
     * the player's feet.
     *
     * <p>{@link #census} classifies the gate but not its cause, and for the
     * whitelist gate that is only half a diagnosis: {@code wl 21} says the crosshair
     * sat on a block outside the pool for every tick of the second, but the pool is
     * a set of <em>positions</em> from the last scan, so the offender could equally
     * be an unbreakable surface, a block of a type nobody whitelisted, or a stale
     * scan. Those want different fixes. Naming it costs one string a second and
     * turns the next run's log into the answer.
     *
     * @param blockId the offending block's registry id, or {@code null} if the gate
     *                did not fire this window
     * @param dx      offending block X minus the player's feet X
     * @param dy      offending block Y minus the player's feet Y
     * @param dz      offending block Z minus the player's feet Z
     * @return the tag to append to the diagnostics line, or {@code ""} if there is
     *         nothing to report
     */
    public static String offenderTag(String blockId, int dx, int dy, int dz) {
        if (blockId == null) return "";
        return String.format(" <%s @ %+d,%+d,%+d>", blockId, dx, dy, dz);
    }

    /** At most this many block types are named; the tail is summed into "+N". */
    private static final int TALLY_LIMIT = 3;

    /**
     * Renders a per-TYPE tally of what the whitelist gate tripped over, as
     * {@code " {dark_prismarine 5 oxidized_copper 4 +2}"}.
     *
     * <p>{@link #offenderTag} names one block and keeps only the last, so it cannot
     * say whether the gate is tripping over ONE type or over a whole palette — and
     * those mean different things. Two readings, and they are told apart by what
     * happens when the type is added to the list, not by this tally alone:
     *
     * <ul>
     *   <li><b>A type the list forgot.</b> Adding it makes it break. Rare.</li>
     *   <li><b>Server-protected geometry</b> — the WorldGuard-held rim, frame and
     *       decoration these mines are built out of. Adding it to the list would NOT
     *       make it break; it would only make the miner hold the attack key into a
     *       surface the server refuses, spending the tick anyway and putting denied
     *       break attempts in the server's log. Refusing it is correct, and the
     *       count is then not a misconfiguration but a measure of how much of the
     *       sweep's travel is spent crossing unbreakable mass.</li>
     * </ul>
     *
     * <p>Read the second way by default: on the 2026-08-04 session all three named
     * types were WorldGuard-protected, and {@code stuck 0/0} across the whole session
     * confirms the list already covers the protected geometry — nothing the miner
     * targeted ever failed to break.
     *
     * <p>The {@code minecraft:} namespace is stripped — every block in a mine carries
     * it, and the line is already chat-width. Sorted by count descending, ties broken
     * by name so the same tally always renders the same way.
     *
     * @param types tick counts by block id; empty or null renders as {@code ""}
     */
    public static String typeTally(Map<String, Integer> types) {
        if (types == null || types.isEmpty()) return "";
        List<Map.Entry<String, Integer>> order = new ArrayList<>(types.entrySet());
        order.sort(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue).reversed()
            .thenComparing(Map.Entry::getKey));

        StringBuilder sb = new StringBuilder(" {");
        int named = 0, tail = 0;
        for (Map.Entry<String, Integer> e : order) {
            if (named < TALLY_LIMIT) {
                if (named > 0) sb.append(' ');
                String id = e.getKey();
                int colon = id.indexOf(':');
                sb.append(colon >= 0 ? id.substring(colon + 1) : id).append(' ').append(e.getValue());
                named++;
            } else {
                tail += e.getValue();
            }
        }
        if (tail > 0) sb.append(" +").append(tail);
        return sb.append('}').toString();
    }
}
