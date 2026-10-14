package ru.smole.addon.util;

import lombok.experimental.UtilityClass;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;

/**
 * The text an entity shows over itself: a text display's text, or any other entity's custom
 * name. Null when it shows nothing. Colour codes are left in; strip them where they matter.
 */
@UtilityClass
public class EntityLabel {

    public String text(Entity entity) {
        if (entity instanceof Display.TextDisplay display) {
            Display.TextDisplay.TextRenderState state = display.textRenderState();
            return state == null || state.text() == null ? null : state.text().getString();
        }

        if (!entity.hasCustomName()) return null;

        Component name = entity.getCustomName();
        return name == null ? null : name.getString();
    }
}
