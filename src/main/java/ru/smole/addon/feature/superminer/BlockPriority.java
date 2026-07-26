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
 * <p>The id is stable row identity across saves, kept for parity with
 * {@code supernuker.BlockSelection} (whose GUI does key its expand state off it).
 * This setting's GUI is a flat three-widget row with nothing to expand, so it
 * addresses rows by list index and does not read the id today.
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
