package ru.smole.addon.setting;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import ru.smole.addon.feature.ChatCommandRow;

final class ChatCommandListCodec {

    static final int MAX_TICKS = 72000;

    private ChatCommandListCodec() {}

    static CompoundTag save(CompoundTag tag, List<ChatCommandRow> rows) {
        ListTag list = new ListTag();
        for (ChatCommandRow row : rows) {
            CompoundTag entry = new CompoundTag();
            entry.putString("regex", row.regex());
            entry.putString("command", row.command());
            entry.putInt("delay", row.delay());
            entry.putInt("cooldown", row.cooldown());
            entry.putBoolean("hide", row.hide());
            list.add(entry);
        }
        tag.put("value", list);
        return tag;
    }

    static List<ChatCommandRow> load(CompoundTag tag) {
        List<ChatCommandRow> rows = new ArrayList<>();
        ListTag list = tag.getListOrEmpty("value");
        for (Tag element : list) {
            if (!(element instanceof CompoundTag entry)) continue;

            String regex = entry.getString("regex").orElse("");
            String command = entry.getString("command").orElse("");
            int delay = clamp(entry.getInt("delay").orElse(0));
            int cooldown = clamp(entry.getInt("cooldown").orElse(0));
            boolean hide = entry.getBoolean("hide").orElse(false);

            rows.add(new ChatCommandRow(regex, command, delay, cooldown, hide));
        }
        return rows;
    }

    private static int clamp(int ticks) {
        return Math.max(0, Math.min(MAX_TICKS, ticks));
    }
}
