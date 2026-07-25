package ru.smole.addon.setting;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import ru.smole.addon.feature.superminer.BlockPriority;

final class BlockPriorityListCodec {

    private BlockPriorityListCodec() {}

    static NbtCompound save(NbtCompound tag, List<BlockPriority> rows) {
        NbtList list = new NbtList();
        for (BlockPriority row : rows) {
            NbtCompound entry = new NbtCompound();
            entry.putString("id", row.getId().toString());
            entry.put("blocks", NbtCodecs.encodeBlocks(row.getBlocks()));
            entry.putInt("priority", row.getPriority());
            list.add(entry);
        }
        tag.put("value", list);
        return tag;
    }

    static List<BlockPriority> load(NbtCompound tag) {
        List<BlockPriority> rows = new ArrayList<>();
        NbtList list = tag.getListOrEmpty("value");
        for (NbtElement element : list) {
            if (!(element instanceof NbtCompound entry)) continue;

            rows.add(BlockPriority.builder()
                    .id(NbtCodecs.parseUuid(entry.getString("id").orElse("")))
                    .blocks(NbtCodecs.decodeBlocks(entry.getListOrEmpty("blocks")))
                    .priority(entry.getInt("priority").orElse(0))
                    .build());
        }
        return rows;
    }
}
