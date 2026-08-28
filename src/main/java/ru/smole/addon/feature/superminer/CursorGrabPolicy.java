package ru.smole.addon.feature.superminer;

public final class CursorGrabPolicy {

    private CursorGrabPolicy() {}

    public static boolean mustRegrab(boolean screenOpen, boolean cursorLocked) {
        return !screenOpen && !cursorLocked;
    }
}
