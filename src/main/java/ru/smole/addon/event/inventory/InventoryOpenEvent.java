package ru.smole.addon.event.inventory;

import lombok.Data;
import lombok.RequiredArgsConstructor;
import net.minecraft.network.chat.Component;


@RequiredArgsConstructor
@Data
public class InventoryOpenEvent {

    private final Component title;
    private final int syncId;
    private boolean isHidden = false;
}
