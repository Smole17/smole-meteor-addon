package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.client.Minecraft;

public final class CursorGrab {

    private CursorGrab() {}

    private static boolean forcing;

    public static boolean forcing() {
        return forcing;
    }

    public static boolean force(Minecraft mc) {
        if (mc == null || mc.mouseHandler == null) return false;
        forcing = true;
        try {
            mc.mouseHandler.grabMouse();
        } finally {
            forcing = false;
        }
        return mc.mouseHandler.isMouseGrabbed();
    }
}
