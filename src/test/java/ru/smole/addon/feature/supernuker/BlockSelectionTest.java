package ru.smole.addon.feature.supernuker;

import meteordevelopment.meteorclient.systems.modules.world.Nuker;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class BlockSelectionTest {

    private BlockSelection base() {
        return BlockSelection.builder()
                .id(UUID.fromString("00000000-0000-0000-0000-000000000001"))
                .firstPoint(new BlockPos(0, 0, 0))
                .secondPoint(new BlockPos(5, 5, 5))
                .subMode(SubMode.LAYER)
                .period(60)
                .bpd(60)
                .reversed(false)
                .action(PlayerActionC2SPacket.Action.START_DESTROY_BLOCK)
                .direction(Direction.UP)
                .listMode(Nuker.ListMode.Blacklist)
                .whitelist(new ArrayList<>())
                .blacklist(new ArrayList<>())
                .includeAir(false)
                .build();
    }

    @Test
    void snapshot_changes_when_first_point_changes() {
        BlockSelection a = base();
        BlockSelection b = a.toBuilder().firstPoint(new BlockPos(1, 0, 0)).build();
        assertNotEquals(a.snapshot(), b.snapshot());
    }

    @Test
    void snapshot_changes_when_second_point_changes() {
        BlockSelection a = base();
        BlockSelection b = a.toBuilder().secondPoint(new BlockPos(99, 5, 5)).build();
        assertNotEquals(a.snapshot(), b.snapshot());
    }

    @Test
    void snapshot_changes_when_sub_mode_changes() {
        BlockSelection a = base();
        BlockSelection b = a.toBuilder().subMode(SubMode.RANDOMISED).build();
        assertNotEquals(a.snapshot(), b.snapshot());
    }

    @Test
    void snapshot_changes_when_reversed_changes() {
        BlockSelection a = base();
        BlockSelection b = a.toBuilder().reversed(true).build();
        assertNotEquals(a.snapshot(), b.snapshot());
    }

    @Test
    void snapshot_stable_when_unrelated_fields_change() {
        BlockSelection a = base();
        BlockSelection b = a.toBuilder()
                .period(120)
                .bpd(10)
                .action(PlayerActionC2SPacket.Action.STOP_DESTROY_BLOCK)
                .direction(Direction.DOWN)
                .listMode(Nuker.ListMode.Whitelist)
                .includeAir(true)
                .build();
        assertEquals(a.snapshot(), b.snapshot());
    }

    @Test
    void create_default_has_random_id_and_origin_points() {
        BlockSelection d = BlockSelection.createDefault();
        assertEquals(BlockPos.ORIGIN, d.getFirstPoint());
        assertEquals(BlockPos.ORIGIN, d.getSecondPoint());
        assertEquals(SubMode.LAYER, d.getSubMode());
        // Two consecutive defaults must have distinct IDs.
        assertNotEquals(d.getId(), BlockSelection.createDefault().getId());
    }
}
