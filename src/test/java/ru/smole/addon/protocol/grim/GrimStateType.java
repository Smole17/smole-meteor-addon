package ru.smole.addon.protocol.grim;

/**
 * The block facts GrimAC's breaking checks read, modelled after PacketEvents'
 * {@code StateType} as the checks use it.
 *
 * <p>Only the properties that appear in a breaking check are here:
 * {@code isAir()}, {@code getHardness()}, {@code getBlastResistance()} and
 * identity against the handful of {@code StateTypes} constants
 * {@code AirLiquidBreak} names.
 *
 * @param name             for readable assertion failures
 * @param hardness         {@code StateType.getHardness()}; {@code -1} is unbreakable
 * @param blastResistance  {@code StateType.getBlastResistance()}; only the kelp
 *                         exemption in {@code AirLiquidBreak} reads it
 */
public record GrimStateType(String name, float hardness, float blastResistance) {

    public static final GrimStateType AIR = new GrimStateType("air", 0f, 0f);
    public static final GrimStateType WATER = new GrimStateType("water", 100f, 100f);
    public static final GrimStateType LAVA = new GrimStateType("lava", 100f, 100f);
    public static final GrimStateType BUBBLE_COLUMN = new GrimStateType("bubble_column", 100f, 100f);
    public static final GrimStateType MOVING_PISTON = new GrimStateType("moving_piston", -1f, 0f);
    public static final GrimStateType LIGHT = new GrimStateType("light", -1f, 0f);
    public static final GrimStateType FIRE = new GrimStateType("fire", 0f, 0f);
    public static final GrimStateType BEDROCK = new GrimStateType("bedrock", -1f, 3600000f);
    public static final GrimStateType STONE = new GrimStateType("stone", 1.5f, 6f);
    public static final GrimStateType DEEPSLATE = new GrimStateType("deepslate", 3f, 6f);

    /** Hardness and blast resistance both zero — the shape the kelp exemption keys on. */
    public static final GrimStateType KELP = new GrimStateType("kelp", 0f, 0f);

    public boolean isAir() {
        return this == AIR;
    }
}
