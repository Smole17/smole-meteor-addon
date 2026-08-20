package ru.smole.addon.protocol;

/**
 * The three digging actions an anticheat inspects, decoupled from
 * {@code ServerboundPlayerActionPacket.Action} so the policy around them stays
 * unit-testable without Minecraft classes.
 *
 * <p>The names are GrimAC's, not Mojang's, because it is Grim's vocabulary the
 * flag messages are written in — {@code type=FINISHED_DIGGING} in an alert is
 * this client's {@code STOP_DESTROY_BLOCK}. Grim's
 * {@code CheckManagerListener.handleDigging} drops every other action id before
 * a check ever sees it, so nothing else needs a constant here.
 */
public enum DigAction {

    /** {@code START_DESTROY_BLOCK} — Grim's {@code START_DIGGING}. */
    START,

    /** {@code ABORT_DESTROY_BLOCK} — Grim's {@code CANCELLED_DIGGING}. */
    CANCEL,

    /** {@code STOP_DESTROY_BLOCK} — Grim's {@code FINISHED_DIGGING}. */
    FINISH
}
