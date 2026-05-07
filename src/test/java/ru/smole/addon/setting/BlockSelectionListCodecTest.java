package ru.smole.addon.setting;

import meteordevelopment.meteorclient.systems.modules.world.Nuker;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.junit.jupiter.api.Test;
import ru.smole.addon.feature.supernuker.BlockSelection;
import ru.smole.addon.feature.supernuker.SubMode;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class BlockSelectionListCodecTest {

    private BlockSelection sel(UUID id, SubMode mode, Nuker.ListMode lm,
                               PlayerActionC2SPacket.Action act, Direction dir,
                               boolean reversed, boolean includeAir, int period, int bpd) {
        return BlockSelection.builder()
                .id(id)
                .firstPoint(new BlockPos(1, 2, 3))
                .secondPoint(new BlockPos(11, 22, 33))
                .subMode(mode)
                .period(period)
                .bpd(bpd)
                .reversed(reversed)
                .action(act)
                .direction(dir)
                .listMode(lm)
                .whitelist(new ArrayList<>())
                .blacklist(new ArrayList<>())
                .includeAir(includeAir)
                .build();
    }

    @Test
    void round_trips_every_enum_combination() {
        List<BlockSelection> rows = List.of(
                sel(UUID.fromString("00000000-0000-0000-0000-000000000001"),
                        SubMode.LAYER, Nuker.ListMode.Blacklist,
                        PlayerActionC2SPacket.Action.START_DESTROY_BLOCK, Direction.UP,
                        false, false, 60, 60),
                sel(UUID.fromString("00000000-0000-0000-0000-000000000002"),
                        SubMode.RANDOMISED, Nuker.ListMode.Whitelist,
                        PlayerActionC2SPacket.Action.STOP_DESTROY_BLOCK, Direction.DOWN,
                        true, true, 1, 1),
                sel(UUID.fromString("00000000-0000-0000-0000-000000000003"),
                        SubMode.LAYER, Nuker.ListMode.Whitelist,
                        PlayerActionC2SPacket.Action.ABORT_DESTROY_BLOCK, Direction.NORTH,
                        false, true, 300, 300)
        );

        NbtCompound saved = BlockSelectionListCodec.save(new NbtCompound(), rows);
        List<BlockSelection> reloaded = BlockSelectionListCodec.load(saved);

        assertEquals(rows, reloaded);
    }

    @Test
    void empty_nbt_loads_empty_list() {
        List<BlockSelection> loaded = BlockSelectionListCodec.load(new NbtCompound());
        assertEquals(List.of(), loaded);
    }

    @Test
    void unknown_sub_mode_falls_back_to_layer() {
        BlockSelection loaded = loadOneWithEnumOverride("subMode", "FROM_THE_FUTURE");
        assertEquals(SubMode.LAYER, loaded.getSubMode());
    }

    @Test
    void unknown_list_mode_falls_back_to_blacklist() {
        BlockSelection loaded = loadOneWithEnumOverride("listMode", "Mauvelist");
        assertEquals(Nuker.ListMode.Blacklist, loaded.getListMode());
    }

    @Test
    void unknown_action_falls_back_to_start_destroy_block() {
        BlockSelection loaded = loadOneWithEnumOverride("action", "RELEASE_USE_ITEM_LATER");
        assertEquals(PlayerActionC2SPacket.Action.START_DESTROY_BLOCK, loaded.getAction());
    }

    @Test
    void unknown_direction_falls_back_to_up() {
        BlockSelection loaded = loadOneWithEnumOverride("direction", "DIAGONAL");
        assertEquals(Direction.UP, loaded.getDirection());
    }

    @Test
    void missing_id_gets_a_fresh_uuid() {
        NbtCompound entry = validEntryNbt();
        entry.remove("id");
        NbtCompound tag = wrapEntries(entry);

        BlockSelection loaded = BlockSelectionListCodec.load(tag).get(0);
        assertNotNull(loaded.getId());
    }

    @Test
    void clamps_period_and_bpd_to_min_one() {
        NbtCompound entry = validEntryNbt();
        entry.putInt("period", 0);
        entry.putInt("bpd", -5);
        NbtCompound tag = wrapEntries(entry);

        BlockSelection loaded = BlockSelectionListCodec.load(tag).get(0);
        assertEquals(1, loaded.getPeriod());
        assertEquals(1, loaded.getBpd());
    }

    private BlockSelection loadOneWithEnumOverride(String key, String badValue) {
        NbtCompound entry = validEntryNbt();
        entry.putString(key, badValue);
        return BlockSelectionListCodec.load(wrapEntries(entry)).get(0);
    }

    private NbtCompound validEntryNbt() {
        NbtCompound entry = new NbtCompound();
        entry.putString("id", UUID.fromString("00000000-0000-0000-0000-000000000001").toString());
        entry.putInt("firstX", 1); entry.putInt("firstY", 2); entry.putInt("firstZ", 3);
        entry.putInt("secondX", 11); entry.putInt("secondY", 22); entry.putInt("secondZ", 33);
        entry.putString("subMode", "LAYER");
        entry.putInt("period", 60);
        entry.putInt("bpd", 60);
        entry.putBoolean("reversed", false);
        entry.putString("action", "START_DESTROY_BLOCK");
        entry.putString("direction", "UP");
        entry.putString("listMode", "Blacklist");
        entry.put("whitelist", new NbtList());
        entry.put("blacklist", new NbtList());
        entry.putBoolean("includeAir", false);
        return entry;
    }

    private NbtCompound wrapEntries(NbtCompound... entries) {
        NbtCompound tag = new NbtCompound();
        NbtList list = new NbtList();
        for (NbtCompound e : entries) list.add(e);
        tag.put("value", list);
        return tag;
    }
}
