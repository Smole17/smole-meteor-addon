package ru.smole.addon.setting;

import ru.smole.addon.compat.ListMode;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import meteordevelopment.meteorclient.systems.modules.world.Nuker;
import net.minecraft.world.level.block.Block;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import ru.smole.addon.feature.supernuker.BlockSelection;
import ru.smole.addon.feature.supernuker.SubMode;

final class BlockSelectionListCodec {

    private BlockSelectionListCodec() {}

    static CompoundTag save(CompoundTag tag, List<BlockSelection> rows) {
        ListTag list = new ListTag();
        for (BlockSelection sel : rows) {
            CompoundTag entry = new CompoundTag();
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

            entry.put("whitelist", NbtCodecs.encodeBlocks(sel.getWhitelist()));
            entry.put("blacklist", NbtCodecs.encodeBlocks(sel.getBlacklist()));
            entry.putBoolean("includeAir", sel.isIncludeAir());

            list.add(entry);
        }
        tag.put("value", list);
        return tag;
    }

    static List<BlockSelection> load(CompoundTag tag) {
        List<BlockSelection> rows = new ArrayList<>();
        ListTag list = tag.getListOrEmpty("value");
        for (Tag element : list) {
            if (!(element instanceof CompoundTag entry)) continue;

            UUID id = NbtCodecs.parseUuid(entry.getString("id").orElse(""));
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
            ServerboundPlayerActionPacket.Action action = parseEnum(ServerboundPlayerActionPacket.Action.class,
                    entry.getString("action").orElse(""),
                    ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK);
            Direction direction = parseEnum(Direction.class,
                    entry.getString("direction").orElse(""), Direction.UP);
            ListMode listMode = parseEnum(ListMode.class,
                    entry.getString("listMode").orElse(""), ListMode.Blacklist);

            List<Block> whitelist = NbtCodecs.decodeBlocks(entry.getListOrEmpty("whitelist"));
            List<Block> blacklist = NbtCodecs.decodeBlocks(entry.getListOrEmpty("blacklist"));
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

    private static <E extends Enum<E>> E parseEnum(Class<E> cls, String name, E fallback) {
        try {
            return Enum.valueOf(cls, name);
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }
}
