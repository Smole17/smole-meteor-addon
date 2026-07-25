package ru.smole.addon.setting;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import net.minecraft.block.Block;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtString;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;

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

    static NbtList encodeBlocks(List<Block> blocks) {
        NbtList list = new NbtList();
        for (Block block : blocks) {
            list.add(NbtString.of(Registries.BLOCK.getId(block).toString()));
        }
        return list;
    }

    static List<Block> decodeBlocks(NbtList list) {
        List<Block> result = new ArrayList<>();
        for (NbtElement element : list) {
            String id = element.asString().orElse("");
            if (id.isEmpty()) continue;
            Identifier ident = Identifier.tryParse(id);
            if (ident == null) continue;
            Block block = Registries.BLOCK.get(ident);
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
