package ru.smole.addon.protocol;

/**
 * What the client knows about the block a digging packet names, reduced to the
 * four facts an anticheat's "you cannot break that" rule is written in.
 *
 * <p>The rule being mirrored is GrimAC's {@code AirLiquidBreak}
 * ({@code checks/impl/breaking/AirLiquidBreak.java}):
 *
 * <pre>
 * boolean invalid = (block == LIGHT &amp;&amp; !holdingALight)
 *         || block.isAir()
 *         || block == WATER || block == LAVA
 *         || block == BUBBLE_COLUMN
 *         || block == MOVING_PISTON
 *         || block == FIRE &amp;&amp; noFireHitbox
 *         || block.getHardness() == -1.0f &amp;&amp; action == FINISHED_DIGGING
 *         || holdingAPiercingWeapon;
 * </pre>
 *
 * <p>Grim evaluates that against <em>its</em> copy of the world, so the flag says
 * nothing about what the client sees — only what the server had at that position
 * when the packet landed. The three groups below are the ones a client can still
 * rule out on its own, and each maps to a clause above:
 *
 * <ul>
 *   <li>{@link #liquid()} — {@code WATER}/{@code LAVA}. A break never <em>produces</em>
 *       one of these, so seeing a fluid here means the packet was aimed at a fluid,
 *       full stop.
 *   <li>{@link #noHitbox()} — {@code BUBBLE_COLUMN}, {@code MOVING_PISTON},
 *       {@code LIGHT} without a light item in hand, {@code FIRE} on a client old
 *       enough to lack the hitbox. Same argument: breaking something else cannot
 *       leave one behind.
 *   <li>{@link #unbreakable()} — {@code getHardness() == -1.0f}, i.e. bedrock and
 *       friends, which only flags on {@code FINISHED_DIGGING} ("the client claims
 *       to have broken an unbreakable block").
 * </ul>
 *
 * <p>{@link #air()} is the fourth, and the awkward one: by the time the packet
 * reaches the wire the client's own prediction has <em>already</em> set the
 * position to air — {@code MultiPlayerGameMode.startPrediction} runs the destroy
 * inside the lambda and sends the packet the lambda returns. So air at send time
 * means "either the break just happened, or this packet was aimed at nothing",
 * and only the prediction flag passed to
 * {@link BreakPacketGuard#inspect} can tell those apart.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 *
 * @param air         the client's world has no block at the position right now
 * @param liquid      the position holds water or lava
 * @param noHitbox    the position holds a block Grim treats as unhittable
 * @param unbreakable {@code hardness == -1}
 */
public record DigBlock(boolean air, boolean liquid, boolean noHitbox, boolean unbreakable) {

    /** An empty position — what every successful break leaves behind. */
    public static final DigBlock AIR = new DigBlock(true, false, false, false);

    /** An ordinary breakable block: the only shape that may carry a whole dig. */
    public static final DigBlock SOLID = new DigBlock(false, false, false, false);

    /** Water or lava. */
    public static DigBlock ofLiquid() {
        return new DigBlock(false, true, false, false);
    }

    /** Bedrock and anything else the server refuses to break. */
    public static DigBlock ofUnbreakable() {
        return new DigBlock(false, false, false, true);
    }

    /** A block Grim considers to have no hitbox at all. */
    public static DigBlock ofNoHitbox() {
        return new DigBlock(false, false, true, false);
    }
}
