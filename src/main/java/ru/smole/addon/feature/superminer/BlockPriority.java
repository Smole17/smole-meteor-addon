package ru.smole.addon.feature.superminer;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import lombok.Builder;
import lombok.Value;
import net.minecraft.block.Block;

/**
 * One row of the block-priorities setting: a set of blocks that share a mining
 * priority level. Higher level = mined first among the blocks already in reach.
 *
 * <p>The id exists so the GUI can key per-row widgets off identity rather than
 * list index — the same reason {@code supernuker.BlockSelection} carries one.
 */
@Value
@Builder(toBuilder = true)
public class BlockPriority {

    UUID id;
    List<Block> blocks;
    int priority;

    public static BlockPriority createDefault() {
        return BlockPriority.builder()
                .id(UUID.randomUUID())
                .blocks(new ArrayList<>())
                .priority(1)
                .build();
    }
}
