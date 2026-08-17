package ru.smole.addon.feature;

import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.event.inventory.InventoryOpenEvent;

public class CopyTitle extends Module {

    public CopyTitle() {
        super(SmoleAddon.CATEGORY, "copy-title", "Copy opened gui titles");
    }

    @EventHandler
    private void onOpenInventory(InventoryOpenEvent event) {
        mc.keyboardHandler.setClipboard(event.getTitle().getString());
    }
}
