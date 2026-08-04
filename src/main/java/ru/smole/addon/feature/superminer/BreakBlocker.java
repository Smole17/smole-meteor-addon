package ru.smole.addon.feature.superminer;

/**
 * The single reason the sweep is not making break progress on a given tick.
 *
 * <p>Ordered the way the real gate is evaluated: everything that makes
 * <em>us</em> hold the attack key up comes first (vanilla cannot break with the
 * key up, so its own terms are moot then), and vanilla's own refusals follow in
 * the order {@code MinecraftClient} evaluates them.
 *
 * <p>Exists because "head sweeps, nothing breaks" has seven distinct causes that
 * look identical from the outside. See {@link BreakGatePolicy}.
 */
public enum BreakBlocker {

    /** Break progress is happening (or at least nothing is stopping it). */
    NONE("ok"),

    /** {@code pause-mining-while-moving} is on and a movement key is down. */
    PAUSED("pause"),

    /** The crosshair rests on a block outside {@code blocksToMineSet}. */
    WHITELIST("wl"),

    /** Vanilla's attack-cooldown latch — see {@link AttackLatchPolicy}. */
    LATCH("latch"),

    /** {@code mouse.isCursorLocked()} is false: window unfocused / cursor freed. */
    CURSOR("cur"),

    /** {@code player.isUsingItem()} — eating, drinking, shield, bow. */
    USING_ITEM("use"),

    /** Held stack carries {@code DataComponentTypes.PIERCING_WEAPON}. */
    PIERCING("prc"),

    /** {@code mc.crosshairTarget} is not a BLOCK hit (entity in the way, or a miss). */
    NO_BLOCK_TARGET("xtgt");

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
