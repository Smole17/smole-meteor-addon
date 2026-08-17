package ru.smole.addon.feature.superminer;

/**
 * The single reason the sweep is not making break progress on a given tick.
 *
 * <p>Ordered the way the real gate is evaluated: everything that makes
 * <em>us</em> hold the attack key up comes first (vanilla cannot break with the
 * key up, so its own terms are moot then), and vanilla's own refusals follow in
 * the order {@code MinecraftClient} evaluates them.
 *
 * <p>Exists because "head sweeps, nothing breaks" has nine distinct causes that
 * look identical from the outside. See {@link BreakGatePolicy}.
 */
public enum BreakBlocker {

    /** Break progress is happening (or at least nothing is stopping it). */
    NONE("ok"),

    /** {@code pause-mining-while-moving} is on and a movement key is down. */
    PAUSED("pause"),

    /** The crosshair rests on a block outside {@code blocksToMineSet}. */
    WHITELIST("wl"),

    /**
     * The crosshair rests on a below-feet block the vertical brakes refuse — both halves,
     * through {@link BelowFeetPolicy}.
     *
     * <p>The selectors never aim at such a block, but the sweep holds the attack key
     * CONTINUOUSLY and vanilla breaks whatever the crosshair crosses, so a pass between
     * two perfectly legal endpoints could take the ground out from under the player with
     * the depth cap fully engaged.
     *
     * <p>Read {@link BelowFeetPolicy} for what happened while this gate asked only the
     * first half: the footing of the cell ahead was one graze from breaking on every
     * feet-level face the miner worked, which is a pit in the body's path and a layer lost
     * to it with no descent decision behind the drop.
     */
    FLOOR("flr"),

    /**
     * The crosshair rests on the step a committed step-ascent carve is sparing.
     *
     * <p>The one block a climb depends on surviving. Nothing aims at it — the carve targets
     * the three cells around it — but the attack key is held CONTINUOUSLY and vanilla breaks
     * whatever the crosshair crosses, so a sweep pass between two legal endpoints would take
     * the step away and leave the miner standing in the hole it was about to climb out of.
     * The same hazard, and the same fix, as {@link #FLOOR}.
     */
    STEP("step"),

    /** Vanilla's attack-cooldown latch — see {@link AttackLatchPolicy}. */
    LATCH("latch"),

    /** {@code mouse.isCursorLocked()} is false: window unfocused / cursor freed. */
    CURSOR("cur"),

    /** {@code player.isUsingItem()} — eating, drinking, shield, bow. */
    USING_ITEM("use"),

    /** Held stack carries {@code DataComponentTypes.PIERCING_WEAPON}. */
    PIERCING("prc"),

    /** {@code mc.crosshairTarget} is not a BLOCK hit (entity in the way, or a miss). */
    NO_BLOCK_TARGET("xtgt"),

    /**
     * Vanilla's post-break dead window: {@code destroyDelay} is still running, so no block
     * can take damage this tick however the key is held. See {@link BreakDelayPolicy}.
     *
     * <p>Last, because that is where {@code continueDestroyBlock} tests it — after every
     * term {@code Minecraft.continueAttack} evaluates on the way in.
     *
     * <p>These ticks are owed and unavoidable, so a non-zero {@code dly} is not a fault:
     * it is the mandated share of a grinding cycle, finally on the line. Five per break is
     * healthy. What is NOT healthy is the window being served while the key is up — it does
     * not run down then, and the census names that tick by its real cause (the release) so
     * the two readings stay distinguishable.
     */
    DELAY("dly");

    private final String label;

    BreakBlocker(String label) {
        this.label = label;
    }

    /** Short token for the one-line diagnostics readout. */
    public String label() {
        return label;
    }

    /** Whether this value means break progress is actually being prevented. */
    public boolean blocked() {
        return this != NONE;
    }
}
