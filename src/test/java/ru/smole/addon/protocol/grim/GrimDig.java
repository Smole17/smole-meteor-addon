package ru.smole.addon.protocol.grim;

import ru.smole.addon.protocol.DigAction;

/**
 * One digging packet as GrimAC sees it on the wire.
 *
 * @param tick    the movement tick the packet arrived in; Grim groups by this in
 *                {@code MultiBreak}/{@code NoSwingBreak} and stamps
 *                {@code AirLiquidBreak}'s kelp exemption with it
 * @param action  START/CANCEL/FINISH — Grim drops every other action id before a
 *                check sees it
 * @param pos     packed position key
 * @param faceId  the raw face byte; {@code InvalidBreak} is the only check that
 *                reads it unvalidated, {@code PositionBreakB} compares it to 0
 * @param swung   whether an animation packet accompanied this tick
 *                ({@code NoSwingBreak})
 */
public record GrimDig(long tick, DigAction action, long pos, int faceId, boolean swung) {

    public static final int DOWN = 0;
    public static final int UP = 1;
    public static final int NORTH = 2;

    public static GrimDig start(long tick, long pos) {
        return new GrimDig(tick, DigAction.START, pos, UP, true);
    }

    public static GrimDig finish(long tick, long pos) {
        return new GrimDig(tick, DigAction.FINISH, pos, UP, true);
    }

    public static GrimDig cancel(long tick, long pos) {
        return new GrimDig(tick, DigAction.CANCEL, pos, UP, true);
    }

    public GrimDig withFace(int face) {
        return new GrimDig(tick, action, pos, face, swung);
    }

    public GrimDig withoutSwing() {
        return new GrimDig(tick, action, pos, faceId, false);
    }
}
