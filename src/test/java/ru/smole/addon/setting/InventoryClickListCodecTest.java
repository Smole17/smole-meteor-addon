package ru.smole.addon.setting;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import org.junit.jupiter.api.Test;
import ru.smole.addon.feature.ClickRow;
import ru.smole.addon.feature.ClickType;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class InventoryClickListCodecTest {

    @Test
    void round_trips_every_click_type() {
        List<ClickRow> rows = List.of(
                new ClickRow("Shop", 13, ClickType.LEFT, true),
                new ClickRow("Shop", 22, ClickType.RIGHT, false),
                new ClickRow("Menu", 0, ClickType.MIDDLE, true),
                new ClickRow("Menu", 4, ClickType.SHIFT_LEFT, true),
                new ClickRow("Menu", 5, ClickType.SHIFT_RIGHT, true),
                new ClickRow("Menu", 8, ClickType.DROP, false),
                new ClickRow("Menu", 9, ClickType.DROP_STACK, false),
                new ClickRow("Menu", 10, ClickType.DOUBLE, true)
        );

        NbtCompound saved = InventoryClickListCodec.save(new NbtCompound(), rows);
        List<ClickRow> reloaded = InventoryClickListCodec.load(saved);

        assertEquals(rows, reloaded);
    }

    @Test
    void unknown_click_type_falls_back_to_left() {
        NbtCompound tag = new NbtCompound();
        NbtList list = new NbtList();
        NbtCompound row = new NbtCompound();
        row.putString("title", "X");
        row.putInt("slot", 3);
        row.putString("clickType", "NEW_CLICK_TYPE_FROM_THE_FUTURE");
        row.putBoolean("hidden", true);
        list.add(row);
        tag.put("value", list);

        List<ClickRow> loaded = InventoryClickListCodec.load(tag);

        assertEquals(1, loaded.size());
        assertEquals(ClickType.LEFT, loaded.getFirst().clickType());
    }

    @Test
    void slot_out_of_range_is_clamped() {
        NbtCompound tag = new NbtCompound();
        NbtList list = new NbtList();
        NbtCompound row = new NbtCompound();
        row.putString("title", "X");
        row.putInt("slot", 999);
        row.putString("clickType", "LEFT");
        row.putBoolean("hidden", true);
        list.add(row);
        tag.put("value", list);

        List<ClickRow> loaded = InventoryClickListCodec.load(tag);

        assertEquals(53, loaded.getFirst().slot());
    }

    @Test
    void negative_slot_is_clamped_to_zero() {
        NbtCompound tag = new NbtCompound();
        NbtList list = new NbtList();
        NbtCompound row = new NbtCompound();
        row.putString("title", "X");
        row.putInt("slot", -5);
        row.putString("clickType", "LEFT");
        row.putBoolean("hidden", true);
        list.add(row);
        tag.put("value", list);

        List<ClickRow> loaded = InventoryClickListCodec.load(tag);

        assertEquals(0, loaded.getFirst().slot());
    }

    @Test
    void empty_nbt_loads_empty_list() {
        List<ClickRow> loaded = InventoryClickListCodec.load(new NbtCompound());
        assertEquals(List.of(), loaded);
    }
}
