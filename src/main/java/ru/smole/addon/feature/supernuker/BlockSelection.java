package ru.smole.addon.feature.supernuker;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import lombok.Builder;
import lombok.Value;
import meteordevelopment.meteorclient.systems.modules.world.Nuker;
import net.minecraft.block.Block;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

@Value
@Builder(toBuilder = true)
public class BlockSelection {

    UUID id;
    BlockPos firstPoint;
    BlockPos secondPoint;
    SubMode subMode;
    int period;
    int bpd;
    boolean reversed;
    PlayerActionC2SPacket.Action action;
    Direction direction;
    Nuker.ListMode listMode;
    List<Block> whitelist;
    List<Block> blacklist;
    boolean includeAir;

    public Snapshot snapshot() {
        return new Snapshot(firstPoint, secondPoint, subMode, reversed);
    }

    public static BlockSelection createDefault() {
        return BlockSelection.builder()
                .id(UUID.randomUUID())
                .firstPoint(BlockPos.ORIGIN)
                .secondPoint(BlockPos.ORIGIN)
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

    public record Snapshot(BlockPos firstPoint, BlockPos secondPoint, SubMode subMode, boolean reversed) {}
}
