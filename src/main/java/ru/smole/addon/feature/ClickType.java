package ru.smole.addon.feature;

import net.minecraft.screen.slot.SlotActionType;

public enum ClickType {
    LEFT(SlotActionType.PICKUP, 0),
    RIGHT(SlotActionType.PICKUP, 1),
    MIDDLE(SlotActionType.CLONE, 2),
    SHIFT_LEFT(SlotActionType.QUICK_MOVE, 0),
    SHIFT_RIGHT(SlotActionType.QUICK_MOVE, 1),
    DROP(SlotActionType.THROW, 0),
    DROP_STACK(SlotActionType.THROW, 1),
    DOUBLE(SlotActionType.PICKUP_ALL, 0);

    public final SlotActionType actionType;
    public final int button;

    ClickType(SlotActionType actionType, int button) {
        this.actionType = actionType;
        this.button = button;
    }
}
