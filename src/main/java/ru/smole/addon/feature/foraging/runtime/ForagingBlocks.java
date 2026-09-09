package ru.smole.addon.feature.foraging.runtime;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import ru.smole.addon.feature.foraging.TreeKind;

/** The Minecraft side of {@link TreeKind}: a representative block per kind, and a kind per block. */
public final class ForagingBlocks {

    private ForagingBlocks() {}

    /** The block whose destroy speed stands for the whole kind when scoring a tool. */
    public static BlockState stateOf(TreeKind kind) {
        return switch (kind) {
            case OAK -> Blocks.OAK_LOG.defaultBlockState();
            case BIRCH -> Blocks.BIRCH_LOG.defaultBlockState();
            case DARK_OAK -> Blocks.DARK_OAK_LOG.defaultBlockState();
            case MUSHROOM -> Blocks.MUSHROOM_STEM.defaultBlockState();
        };
    }

    /** The kind this block belongs to, or null for anything that is not a trunk block. */
    public static TreeKind kindOf(BlockState state) {
        if (state == null || state.isAir()) return null;
        return TreeKind.ofBlockId(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
    }
}
