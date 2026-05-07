package ru.smole.addon.feature;

import net.minecraft.screen.slot.SlotActionType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ClickTypeTest {

    @Test
    void left_is_pickup_button_0() {
        assertEquals(SlotActionType.PICKUP, ClickType.LEFT.actionType);
        assertEquals(0, ClickType.LEFT.button);
    }

    @Test
    void right_is_pickup_button_1() {
        assertEquals(SlotActionType.PICKUP, ClickType.RIGHT.actionType);
        assertEquals(1, ClickType.RIGHT.button);
    }

    @Test
    void middle_is_clone_button_2() {
        assertEquals(SlotActionType.CLONE, ClickType.MIDDLE.actionType);
        assertEquals(2, ClickType.MIDDLE.button);
    }

    @Test
    void shift_left_is_quick_move_button_0() {
        assertEquals(SlotActionType.QUICK_MOVE, ClickType.SHIFT_LEFT.actionType);
        assertEquals(0, ClickType.SHIFT_LEFT.button);
    }

    @Test
    void shift_right_is_quick_move_button_1() {
        assertEquals(SlotActionType.QUICK_MOVE, ClickType.SHIFT_RIGHT.actionType);
        assertEquals(1, ClickType.SHIFT_RIGHT.button);
    }

    @Test
    void drop_is_throw_button_0() {
        assertEquals(SlotActionType.THROW, ClickType.DROP.actionType);
        assertEquals(0, ClickType.DROP.button);
    }

    @Test
    void drop_stack_is_throw_button_1() {
        assertEquals(SlotActionType.THROW, ClickType.DROP_STACK.actionType);
        assertEquals(1, ClickType.DROP_STACK.button);
    }

    @Test
    void double_is_pickup_all_button_0() {
        assertEquals(SlotActionType.PICKUP_ALL, ClickType.DOUBLE.actionType);
        assertEquals(0, ClickType.DOUBLE.button);
    }
}
