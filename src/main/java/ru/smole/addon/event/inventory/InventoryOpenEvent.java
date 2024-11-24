package ru.smole.addon.event.inventory;

import lombok.Data;
import lombok.RequiredArgsConstructor;
import net.minecraft.text.Text;


@RequiredArgsConstructor
@Data
public class InventoryOpenEvent {

    private final Text title;
    private final int syncId;
    private boolean isHidden = false;
}
