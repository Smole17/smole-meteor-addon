package ru.smole.addon.feature;

import net.minecraft.world.inventory.ContainerInput;

public enum ClickType {
    LEFT(ContainerInput.PICKUP, 0),
    RIGHT(ContainerInput.PICKUP, 1),
    MIDDLE(ContainerInput.CLONE, 2),
    SHIFT_LEFT(ContainerInput.QUICK_MOVE, 0),
    SHIFT_RIGHT(ContainerInput.QUICK_MOVE, 1),
    DROP(ContainerInput.THROW, 0),
    DROP_STACK(ContainerInput.THROW, 1),
    DOUBLE(ContainerInput.PICKUP_ALL, 0);

    public final ContainerInput actionType;
    public final int button;

    ClickType(ContainerInput actionType, int button) {
        this.actionType = actionType;
        this.button = button;
    }
}
