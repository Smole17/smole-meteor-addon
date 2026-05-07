package ru.smole.addon.setting;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import meteordevelopment.meteorclient.systems.modules.world.Nuker;
import net.minecraft.block.Block;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtString;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.registry.Registries;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import ru.smole.addon.feature.supernuker.BlockSelection;
import ru.smole.addon.feature.supernuker.SubMode;

final class BlockSelectionListCodec {

    private BlockSelectionListCodec() {}

    static NbtCompound save(NbtCompound tag, List<BlockSelection> rows) {
        NbtList list = new NbtList();
        for (BlockSelection sel : rows) {
            NbtCompound entry = new NbtCompound();
            entry.putString("id", sel.getId().toString());

            entry.putInt("firstX", sel.getFirstPoint().getX());
            entry.putInt("firstY", sel.getFirstPoint().getY());
            entry.putInt("firstZ", sel.getFirstPoint().getZ());
            entry.putInt("secondX", sel.getSecondPoint().getX());
            entry.putInt("secondY", sel.getSecondPoint().getY());
            entry.putInt("secondZ", sel.getSecondPoint().getZ());

            entry.putString("subMode", sel.getSubMode().name());
            entry.putInt("period", sel.getPeriod());
            entry.putInt("bpd", sel.getBpd());
            entry.putBoolean("reversed", sel.isReversed());
            entry.putString("action", sel.getAction().name());
            entry.putString("direction", sel.getDirection().name());
            entry.putString("listMode", sel.getListMode().name());

            entry.put("whitelist", encodeBlocks(sel.getWhitelist()));
            entry.put("blacklist", encodeBlocks(sel.getBlacklist()));
            entry.putBoolean("includeAir", sel.isIncludeAir());

            list.add(entry);
        }
        tag.put("value", list);
        return tag;
    }

    static List<BlockSelection> load(NbtCompound tag) {
        List<BlockSelection> rows = new ArrayList<>();
        NbtList list = tag.getListOrEmpty("value");
        for (NbtElement element : list) {
            if (!(element instanceof NbtCompound entry)) continue;

            UUID id = parseUuid(entry.getString("id").orElse(""));
            BlockPos first = new BlockPos(
                    entry.getInt("firstX").orElse(0),
                    entry.getInt("firstY").orElse(0),
                    entry.getInt("firstZ").orElse(0));
            BlockPos second = new BlockPos(
                    entry.getInt("secondX").orElse(0),
                    entry.getInt("secondY").orElse(0),
                    entry.getInt("secondZ").orElse(0));

            SubMode subMode = parseEnum(SubMode.class,
                    entry.getString("subMode").orElse(""), SubMode.LAYER);
            int period = Math.max(1, entry.getInt("period").orElse(60));
            int bpd = Math.max(1, entry.getInt("bpd").orElse(60));
            boolean reversed = entry.getBoolean("reversed").orElse(false);
            PlayerActionC2SPacket.Action action = parseEnum(PlayerActionC2SPacket.Action.class,
                    entry.getString("action").orElse(""),
                    PlayerActionC2SPacket.Action.START_DESTROY_BLOCK);
            Direction direction = parseEnum(Direction.class,
                    entry.getString("direction").orElse(""), Direction.UP);
            Nuker.ListMode listMode = parseEnum(Nuker.ListMode.class,
                    entry.getString("listMode").orElse(""), Nuker.ListMode.Blacklist);

            List<Block> whitelist = decodeBlocks(entry.getListOrEmpty("whitelist"));
            List<Block> blacklist = decodeBlocks(entry.getListOrEmpty("blacklist"));
            boolean includeAir = entry.getBoolean("includeAir").orElse(false);

            rows.add(BlockSelection.builder()
                    .id(id)
                    .firstPoint(first)
                    .secondPoint(second)
                    .subMode(subMode)
                    .period(period)
                    .bpd(bpd)
                    .reversed(reversed)
                    .action(action)
                    .direction(direction)
                    .listMode(listMode)
                    .whitelist(whitelist)
                    .blacklist(blacklist)
                    .includeAir(includeAir)
                    .build());
        }
        return rows;
    }

    private static NbtList encodeBlocks(List<Block> blocks) {
        NbtList list = new NbtList();
        for (Block block : blocks) {
            list.add(NbtString.of(Registries.BLOCK.getId(block).toString()));
        }
        return list;
    }

    private static List<Block> decodeBlocks(NbtList list) {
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

    private static UUID parseUuid(String s) {
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return UUID.randomUUID();
        }
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> cls, String name, E fallback) {
        try {
            return Enum.valueOf(cls, name);
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }
}
