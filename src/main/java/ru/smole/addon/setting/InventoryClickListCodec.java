package ru.smole.addon.setting;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import ru.smole.addon.feature.ClickRow;
import ru.smole.addon.feature.ClickType;

final class InventoryClickListCodec {

    private InventoryClickListCodec() {}

    static NbtCompound save(NbtCompound tag, List<ClickRow> rows) {
        NbtList list = new NbtList();
        for (ClickRow row : rows) {
            NbtCompound entry = new NbtCompound();
            entry.putString("title", row.title());
            entry.putInt("slot", row.slot());
            entry.putString("clickType", row.clickType().name());
            entry.putBoolean("hidden", row.hidden());
            list.add(entry);
        }
        tag.put("value", list);
        return tag;
    }

    static List<ClickRow> load(NbtCompound tag) {
        List<ClickRow> rows = new ArrayList<>();
        NbtList list = tag.getListOrEmpty("value");
        for (NbtElement element : list) {
            if (!(element instanceof NbtCompound entry)) continue;

            String title = entry.getString("title").orElse("");
            int slot = Math.max(0, Math.min(53, entry.getInt("slot").orElse(0)));
            ClickType clickType = parseClickType(entry.getString("clickType").orElse("LEFT"));
            boolean hidden = entry.getBoolean("hidden").orElse(true);

            rows.add(new ClickRow(title, slot, clickType, hidden));
        }
        return rows;
    }

    // Unknown names fall back to LEFT so saves written by a newer enum variant still load.
    private static ClickType parseClickType(String name) {
        try {
            return ClickType.valueOf(name);
        } catch (IllegalArgumentException e) {
            return ClickType.LEFT;
        }
    }
}
