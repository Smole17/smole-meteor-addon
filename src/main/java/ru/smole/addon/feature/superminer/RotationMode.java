package ru.smole.addon.feature.superminer;

/** How the miner's aim reaches the server. See {@code ServerAim}. */
public enum RotationMode {
    /** The miner turns the player: the camera follows and vanilla breaks what the crosshair is on. */
    Client,
    /** The aim leaves only in the movement packet: the camera stays the player's own. */
    Silent
}
