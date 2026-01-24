package ru.smole.addon.feature;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

import lombok.val;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BlockListSetting;
import meteordevelopment.meteorclient.settings.BlockPosSetting;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.world.Nuker;
import meteordevelopment.meteorclient.systems.modules.world.Nuker.SortMode;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.meteorclient.utils.world.BlockIterator;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import ru.smole.addon.SmoleAddon;

public class SuperNuker extends Module {

    public SuperNuker() {
        super(SmoleAddon.CATEGORY, "super-nuker", "Super puper nuker");
    }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgWhitelist = settings.createGroup("Whitelist");

    private final Setting<SuperNukerMode> mode = sgGeneral.add(
            new EnumSetting.Builder<SuperNukerMode>()
                    .name("mode")
                    .defaultValue(SuperNukerMode.LAYER_CUBE)
                    .build()
    );

    private final Setting<BlockPos> firstPoint = sgGeneral.add(new BlockPosSetting.Builder()
            .name("first-point")
            .defaultValue(BlockPos.ORIGIN)
            .visible(() -> mode.get() != SuperNukerMode.SPHERE)
            .build());

    private final Setting<BlockPos> secondPoint = sgGeneral.add(new BlockPosSetting.Builder()
            .name("second-point")
            .defaultValue(BlockPos.ORIGIN)
            .visible(() -> mode.get() != SuperNukerMode.SPHERE)
            .build());

    private final Setting<Double> range = sgGeneral.add(new DoubleSetting.Builder()
            .name("range")
            .description("The break range.")
            .defaultValue(4)
            .min(0)
            .visible(() -> mode.get() == SuperNukerMode.SPHERE)
            .build()
    );

    private final Setting<SortMode> sortMode = sgGeneral.add(new EnumSetting.Builder<SortMode>()
            .name("sort-mode")
            .description("The blocks you want to mine first.")
            .defaultValue(SortMode.Closest)
            .visible(() -> mode.get() == SuperNukerMode.SPHERE)
            .build()
    );

    private final Setting<Integer> period = sgGeneral.add(new IntSetting.Builder()
            .name("period")
            .description("In ticks")
            .min(1)
            .defaultValue(60)
            .sliderRange(1, 300)
            .build());

    private final Setting<Integer> bpd = sgGeneral.add(new IntSetting.Builder()
            .name("blocks-per-period")
            .min(1)
            .defaultValue(60)
            .sliderRange(1, 300)
            .visible(() -> mode.get() != SuperNukerMode.LAYER_CUBE)
            .build());

    private final Setting<Boolean> reversed = sgGeneral.add(new BoolSetting.Builder()
            .name("reversed")
            .defaultValue(false)
            .visible(() -> mode.get() == SuperNukerMode.LAYER_CUBE)
            .build()
    );
    private final Setting<PlayerActionC2SPacket.Action> action = sgGeneral.add(
            new EnumSetting.Builder<PlayerActionC2SPacket.Action>()
                    .name("action")
                    .defaultValue(PlayerActionC2SPacket.Action.START_DESTROY_BLOCK)
                    .build()
    );
    private final Setting<Direction> direction = sgGeneral.add(new EnumSetting.Builder<Direction>()
            .name("direction")
            .defaultValue(Direction.UP)
            .build()
    );
    private final Setting<Boolean> blocksBrokenMessage = sgGeneral.add(new BoolSetting.Builder()
            .name("broken-blocks-message")
            .description("Notify about broken blocks.")
            .defaultValue(false)
            .build()
    );
    private final Setting<Nuker.ListMode> listMode = sgWhitelist.add(
            new EnumSetting.Builder<Nuker.ListMode>()
                    .name("list-mode")
                    .description("Selection mode.")
                    .defaultValue(Nuker.ListMode.Blacklist)
                    .build()
    );

    private final Setting<List<Block>> blacklist = sgWhitelist.add(new BlockListSetting.Builder()
            .name("blacklist")
            .description("The blocks you don't want to mine.")
            .visible(() -> listMode.get() == Nuker.ListMode.Blacklist)
            .build()
    );

    private final Setting<List<Block>> whitelist = sgWhitelist.add(new BlockListSetting.Builder()
            .name("whitelist")
            .description("The blocks you want to mine.")
            .visible(() -> listMode.get() == Nuker.ListMode.Whitelist)
            .build()
    );
    private final Setting<Boolean> includeAir = sgWhitelist.add(new BoolSetting.Builder()
            .name("include-air")
            .build()
    );

    private final List<BlockPos> nearbyBlocks = new ArrayList<>();
    private int maxY;
    private int minY;
    private int ticksLeft;

    @Override
    public void onActivate() {
        ticksLeft = 0;

        if (mode.get() != SuperNukerMode.LAYER_CUBE) {
            return;
        }

        maxY = Math.max(firstPoint.get().getY(), secondPoint.get().getY());
        minY = Math.min(firstPoint.get().getY(), secondPoint.get().getY());
    }

    @EventHandler
    public void onTick(TickEvent.Post event) {
        switch (mode.get()) {
            case LAYER_CUBE -> tickLayer();
            case RANDOMISED_CUBE -> tickRandomisedCube();
            case SPHERE -> tickNearby();
        }
    }

    private void tickLayer() {
        if (maxY < minY || (reversed.get() && minY > maxY)) {
            toggle();
            toggle();
            return;
        }

        if (--ticksLeft > 0) {
            return;
        }

        ticksLeft = period.get();

        val first = firstPoint.get().withY(reversed.get() ? minY : maxY);
        val second = secondPoint.get().withY(reversed.get() ? minY : maxY);

        List<BlockPos> positions = getBlocks(first, second);
        for (BlockPos blockPos : positions) {
            sendActionPacket(blockPos);
        }

        if (blocksBrokenMessage.get()) {
            ChatUtils.info("%s blocks broken." .formatted(positions.size()));
        }

        if (reversed.get()) {
            minY += 1;
        } else {
            maxY -= 1;
        }
    }

    private void tickRandomisedCube() {
        if (--ticksLeft > 0) {
            return;
        }

        ticksLeft = period.get();

        val first = firstPoint.get();
        val second = secondPoint.get();

        val blocks = getBlocks(first, second);

        Collections.shuffle(blocks);

        int count = 0;
        for (BlockPos blockPos : blocks) {
            if (count >= bpd.get()) {
                break;
            }

            count++;
            sendActionPacket(blockPos);
        }

        if (blocksBrokenMessage.get()) {
            ChatUtils.info("%s blocks broken." .formatted(count));
        }
    }

    private List<BlockPos> getBlocks(BlockPos first, BlockPos second) {
        return BlockPos.stream(first, second)
                .filter(pos -> {
                    val blockState = mc.world.getBlockState(pos);

                    if (blockState.isAir()) {
                        return includeAir.get();
                    }
                    if (listMode.get() == Nuker.ListMode.Whitelist && !whitelist.get()
                            .contains(blockState.getBlock())) {
                        return false;
                    }

                    return listMode.get() != Nuker.ListMode.Blacklist || !blacklist.get()
                            .contains(blockState.getBlock());
                })
                .map(BlockPos::mutableCopy)
                .collect(Collectors.toList());
    }

    private void tickNearby() {
        if (--ticksLeft > 0) {
            return;
        }

        ticksLeft = period.get();

        double rangeSq = Math.pow(range.get(), 2);

        double pX = mc.player.getX(), pY = mc.player.getY(), pZ = mc.player.getZ();

        BlockIterator.register((int) Math.ceil(range.get() + 1), range.get().intValue(),
                (blockPos, blockState) -> {
                    Vec3d center = blockPos.toCenterPos();
                    if (Utils.squaredDistance(pX, pY, pZ, center.getX(), center.getY(),
                            center.getZ()) > rangeSq) {
                        return;
                    }

                    if (blockState.isAir() && includeAir.get()) {
                        nearbyBlocks.add(blockPos.toImmutable());
                        return;
                    }

                    if (listMode.get() == Nuker.ListMode.Whitelist && !whitelist.get()
                            .contains(blockState.getBlock())) {
                        return;
                    }

                    if (listMode.get() == Nuker.ListMode.Blacklist && blacklist.get()
                            .contains(blockState.getBlock())) {
                        return;
                    }

                    nearbyBlocks.add(blockPos.toImmutable());
                });

        BlockIterator.after(() -> {
            if (sortMode.get() == SortMode.TopDown) {
                nearbyBlocks.sort(Comparator.comparingDouble(value -> -value.getY()));
            } else if (sortMode.get() != SortMode.None) {
                nearbyBlocks.sort(Comparator.comparingDouble(value ->
                        Utils.squaredDistance(pX, pY, pZ, value.getX() + 0.5, value.getY() + 0.5,
                                value.getZ() + 0.5) * (sortMode.get() == SortMode.Closest ? 1
                                : -1)));
            }

            if (nearbyBlocks.isEmpty()) {
                return;
            }

            int count = 0;
            for (BlockPos blockPos : nearbyBlocks) {
                if (count >= bpd.get()) {
                    break;
                }

                count++;
                sendActionPacket(blockPos);
            }

            if (blocksBrokenMessage.get()) {
                ChatUtils.info("%s blocks broken." .formatted(count));
            }

            nearbyBlocks.clear();
        });
    }

    private void sendActionPacket(BlockPos pos) {
        mc.getNetworkHandler()
                .sendPacket(new PlayerActionC2SPacket(action.get(), pos, direction.get()));
    }

    private enum SuperNukerMode {
        LAYER_CUBE,
        RANDOMISED_CUBE,
        SPHERE
    }
}
