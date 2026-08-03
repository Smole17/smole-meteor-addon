package ru.smole.addon.feature.superminer.failsafe;

/**
 * Whether a server-imposed move is worth arming the teleport probe for, and how far
 * it has to be.
 *
 * <p>The check shipped disabled, and its own setting description told the operator
 * to leave it that way. The reason was a single flat threshold: a mine that resets
 * by teleporting the player upward every cycle tripped it every cycle. The fix is
 * not a bigger number, it is a second question — <em>where</em> did it put you.
 *
 * <ul>
 *   <li><b>Inside your own mine</b> — the reset's own territory. The bar has to sit
 *       above whatever the reset moves you, so it is high.</li>
 *   <li><b>Outside it</b> — something the reset never does. A much shorter hop is
 *       already an answer.</li>
 * </ul>
 *
 * <p>A cross-world move is not represented here. Coordinates in two different worlds
 * are not commensurable, so the caller resolves the world verdict first and never
 * reaches this class on a tick the world changed.
 *
 * <p>Pure.
 */
public final class TeleportScopePolicy {

    /** @param thresholdBlocks meaningless when {@code arm} is false */
    public record Decision(boolean arm, double thresholdBlocks) { }

    private static final Decision STAND_DOWN = new Decision(false, 0);

    private TeleportScopePolicy() { }

    /**
     * @param sameWorldEnabled the operator armed the same-world teleport check
     * @param insideArea       the DESTINATION is inside the configured mining area.
     *                         Always true when {@code use-area} is off, which is what
     *                         makes free-Sweep fall through to the high bar.
     * @param normalBlocks     bar for a destination inside the area
     * @param escapeBlocks     bar for a destination outside it
     */
    public static Decision decide(boolean sameWorldEnabled, boolean insideArea,
                                  double normalBlocks, double escapeBlocks) {
        if (!sameWorldEnabled) return STAND_DOWN;
        return new Decision(true, insideArea ? normalBlocks : escapeBlocks);
    }
}
