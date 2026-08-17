package ru.smole.addon.setting;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import net.minecraft.world.level.block.Block;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;

/**
 * NBT encode/decode helpers shared by the custom settings codecs in this package.
 *
 * <p>Block lists round-trip as registry ids. Decoding is deliberately tolerant: an
 * id that no longer resolves (a removed mod block, a renamed vanilla block) is
 * skipped rather than failing the whole entry, so one stale id cannot wipe a user's
 * configured row.
 */
final class NbtCodecs {

    private NbtCodecs() {}

    static ListTag encodeBlocks(List<Block> blocks) {
        ListTag list = new ListTag();
        for (Block block : blocks) {
            list.add(StringTag.valueOf(BuiltInRegistries.BLOCK.getKey(block).toString()));
        }
        return list;
    }

    static List<Block> decodeBlocks(ListTag list) {
        List<Block> result = new ArrayList<>();
        for (Tag element : list) {
            String id = element.asString().orElse("");
            if (id.isEmpty()) continue;
            Identifier ident = Identifier.tryParse(id);
            if (ident == null) continue;
            Block block = BuiltInRegistries.BLOCK.getValue(ident);
            if (block != null) result.add(block);
        }
        return result;
    }

    /** A stored row id, or a fresh one when the stored value is absent or corrupt —
     *  the id is GUI bookkeeping, so an unparseable one must not drop the row. */
    static UUID parseUuid(String s) {
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return UUID.randomUUID();
        }
    }
}
