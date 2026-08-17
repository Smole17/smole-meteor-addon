package ru.smole.addon.feature.supernuker;

import ru.smole.addon.compat.ListMode;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import lombok.Builder;
import lombok.Value;
import meteordevelopment.meteorclient.systems.modules.world.Nuker;
import net.minecraft.world.level.block.Block;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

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
    ServerboundPlayerActionPacket.Action action;
    Direction direction;
    ListMode listMode;
    List<Block> whitelist;
    List<Block> blacklist;
    boolean includeAir;

    public Snapshot snapshot() {
        return new Snapshot(firstPoint, secondPoint, subMode, reversed);
    }

    public static BlockSelection createDefault() {
        return BlockSelection.builder()
                .id(UUID.randomUUID())
                .firstPoint(BlockPos.ZERO)
                .secondPoint(BlockPos.ZERO)
                .subMode(SubMode.LAYER)
                .period(60)
                .bpd(60)
                .reversed(false)
                .action(ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK)
                .direction(Direction.UP)
                .listMode(ListMode.Blacklist)
                .whitelist(new ArrayList<>())
                .blacklist(new ArrayList<>())
                .includeAir(false)
                .build();
    }

    public record Snapshot(BlockPos firstPoint, BlockPos secondPoint, SubMode subMode, boolean reversed) {}
}
