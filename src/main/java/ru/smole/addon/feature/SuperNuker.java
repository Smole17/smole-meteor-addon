package ru.smole.addon.feature;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BlockListSetting;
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
import net.minecraft.block.BlockState;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.feature.supernuker.BlockSelection;
import ru.smole.addon.feature.supernuker.BlockSelectionRuntime;
import ru.smole.addon.setting.BlockSelectionListSetting;

public class SuperNuker extends Module {

    public SuperNuker() {
        super(SmoleAddon.CATEGORY, "super-nuker", "Super puper nuker");
    }

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgSelections = settings.createGroup("Selections");
    private final SettingGroup sgSphere = settings.createGroup("Sphere");
    private final SettingGroup sgSphereWhitelist = settings.createGroup("Sphere Whitelist");

    private final Setting<SuperNukerMode> mode = sgGeneral.add(
            new EnumSetting.Builder<SuperNukerMode>()
                    .name("mode")
                    .defaultValue(SuperNukerMode.MULTI_CUBE)
                    .build()
    );

    private final Setting<Boolean> blocksBrokenMessage = sgGeneral.add(new BoolSetting.Builder()
            .name("broken-blocks-message")
            .description("Notify about broken blocks (sum across selections / sphere).")
            .defaultValue(false)
            .build()
    );

    private final Setting<List<BlockSelection>> selections = sgSelections.add(
            new BlockSelectionListSetting.Builder()
                    .name("selections")
                    .description("Cube selections processed each tick.")
                    .visible(() -> mode.get() == SuperNukerMode.MULTI_CUBE)
                    .build()
    );

    // ---- SPHERE settings (unchanged behavior) ----

    private final Setting<Double> range = sgSphere.add(new DoubleSetting.Builder()
            .name("range")
            .description("The break range.")
            .defaultValue(4)
            .min(0)
            .visible(() -> mode.get() == SuperNukerMode.SPHERE)
            .build()
    );

    private final Setting<SortMode> sortMode = sgSphere.add(new EnumSetting.Builder<SortMode>()
            .name("sort-mode")
            .description("The blocks you want to mine first.")
            .defaultValue(SortMode.Closest)
            .visible(() -> mode.get() == SuperNukerMode.SPHERE)
            .build()
    );

    private final Setting<Integer> spherePeriod = sgSphere.add(new IntSetting.Builder()
            .name("period")
            .description("In ticks")
            .min(1)
            .defaultValue(60)
            .sliderRange(1, 300)
            .visible(() -> mode.get() == SuperNukerMode.SPHERE)
            .build());

    private final Setting<Integer> sphereBpd = sgSphere.add(new IntSetting.Builder()
            .name("blocks-per-period")
            .min(1)
            .defaultValue(60)
            .sliderRange(1, 300)
            .visible(() -> mode.get() == SuperNukerMode.SPHERE)
            .build());

    private final Setting<PlayerActionC2SPacket.Action> sphereAction = sgSphere.add(
            new EnumSetting.Builder<PlayerActionC2SPacket.Action>()
                    .name("action")
                    .defaultValue(PlayerActionC2SPacket.Action.START_DESTROY_BLOCK)
                    .visible(() -> mode.get() == SuperNukerMode.SPHERE)
                    .build()
    );

    private final Setting<Direction> sphereDirection = sgSphere.add(new EnumSetting.Builder<Direction>()
            .name("direction")
            .defaultValue(Direction.UP)
            .visible(() -> mode.get() == SuperNukerMode.SPHERE)
            .build()
    );

    private final Setting<Nuker.ListMode> sphereListMode = sgSphereWhitelist.add(
            new EnumSetting.Builder<Nuker.ListMode>()
                    .name("list-mode")
                    .defaultValue(Nuker.ListMode.Blacklist)
                    .visible(() -> mode.get() == SuperNukerMode.SPHERE)
                    .build()
    );

    private final Setting<List<Block>> sphereBlacklist = sgSphereWhitelist.add(new BlockListSetting.Builder()
            .name("blacklist")
            .description("The blocks you don't want to mine.")
            .visible(() -> mode.get() == SuperNukerMode.SPHERE
                    && sphereListMode.get() == Nuker.ListMode.Blacklist)
            .build()
    );

    private final Setting<List<Block>> sphereWhitelist = sgSphereWhitelist.add(new BlockListSetting.Builder()
            .name("whitelist")
            .description("The blocks you want to mine.")
            .visible(() -> mode.get() == SuperNukerMode.SPHERE
                    && sphereListMode.get() == Nuker.ListMode.Whitelist)
            .build()
    );

    private final Setting<Boolean> sphereIncludeAir = sgSphereWhitelist.add(new BoolSetting.Builder()
            .name("include-air")
            .visible(() -> mode.get() == SuperNukerMode.SPHERE)
            .build()
    );

    // ---- runtime state ----

    private final Map<UUID, BlockSelectionRuntime> runtimes = new HashMap<>();
    private final List<BlockPos> nearbyBlocks = new ArrayList<>();
    private int sphereTicksLeft;

    @Override
    public void onActivate() {
        runtimes.clear();
        sphereTicksLeft = 0;
    }

    @Override
    public void onDeactivate() {
        runtimes.clear();
        nearbyBlocks.clear();
    }

    @EventHandler
    public void onTick(TickEvent.Post event) {
        switch (mode.get()) {
            case MULTI_CUBE -> tickMultiCube();
            case SPHERE -> tickSphere();
        }
    }

    private void tickMultiCube() {
        if (mc.world == null) return;
        List<BlockSelection> list = selections.get();
        pruneStaleRuntimes(list);

        int totalBroken = 0;
        for (BlockSelection sel : list) {
            BlockSelectionRuntime rt = runtimes.computeIfAbsent(sel.getId(),
                    id -> new BlockSelectionRuntime());
            totalBroken += tickSelection(sel, rt);
        }

        if (blocksBrokenMessage.get() && totalBroken > 0) {
            ChatUtils.info("%s blocks broken.".formatted(totalBroken));
        }
    }

    private void pruneStaleRuntimes(List<BlockSelection> active) {
        Set<UUID> live = new HashSet<>();
        for (BlockSelection sel : active) live.add(sel.getId());
        runtimes.keySet().removeIf(id -> !live.contains(id));
    }

    private int tickSelection(BlockSelection sel, BlockSelectionRuntime rt) {
        BlockSelection.Snapshot snap = sel.snapshot();
        if (rt.lastSnapshot == null || !rt.lastSnapshot.equals(snap)) {
            rt.ticksLeft = 0;
            rt.minY = Math.min(sel.getFirstPoint().getY(), sel.getSecondPoint().getY());
            rt.maxY = Math.max(sel.getFirstPoint().getY(), sel.getSecondPoint().getY());
            rt.done = false;
            rt.lastSnapshot = snap;
        }

        if (rt.done) return 0;
        if (--rt.ticksLeft > 0) return 0;
        rt.ticksLeft = sel.getPeriod();

        return switch (sel.getSubMode()) {
            case LAYER -> tickLayer(sel, rt);
            case RANDOMISED -> tickRandomised(sel, rt);
        };
    }

    private int tickLayer(BlockSelection sel, BlockSelectionRuntime rt) {
        if (rt.maxY < rt.minY) {
            rt.done = true;
            return 0;
        }
        int layerY = sel.isReversed() ? rt.minY : rt.maxY;
        BlockPos a = sel.getFirstPoint().withY(layerY);
        BlockPos b = sel.getSecondPoint().withY(layerY);

        List<BlockPos> targets = filteredPositions(sel, a, b);
        for (BlockPos pos : targets) {
            sendActionPacket(pos, sel.getAction(), sel.getDirection());
        }

        if (sel.isReversed()) rt.minY++; else rt.maxY--;
        return targets.size();
    }

    private int tickRandomised(BlockSelection sel, BlockSelectionRuntime rt) {
        List<BlockPos> all = filteredPositions(sel, sel.getFirstPoint(), sel.getSecondPoint());
        Collections.shuffle(all);
        int count = 0;
        for (BlockPos pos : all) {
            if (count >= sel.getBpd()) break;
            sendActionPacket(pos, sel.getAction(), sel.getDirection());
            count++;
        }
        return count;
    }

    private List<BlockPos> filteredPositions(BlockSelection sel, BlockPos a, BlockPos b) {
        return BlockPos.stream(a, b)
                .filter(pos -> matchesFilter(sel, pos))
                .map(BlockPos::mutableCopy)
                .collect(Collectors.toList());
    }

    private boolean matchesFilter(BlockSelection sel, BlockPos pos) {
        BlockState state = mc.world.getBlockState(pos);
        if (state.isAir()) return sel.isIncludeAir();
        Block block = state.getBlock();
        return switch (sel.getListMode()) {
            case Whitelist -> sel.getWhitelist().contains(block);
            case Blacklist -> !sel.getBlacklist().contains(block);
        };
    }

    // ---- SPHERE — preserved verbatim from previous SuperNuker ----

    private void tickSphere() {
        if (--sphereTicksLeft > 0) {
            return;
        }

        sphereTicksLeft = spherePeriod.get();

        double rangeSq = Math.pow(range.get(), 2);

        double pX = mc.player.getX(), pY = mc.player.getY(), pZ = mc.player.getZ();

        BlockIterator.register((int) Math.ceil(range.get() + 1), range.get().intValue(),
                (blockPos, blockState) -> {
                    Vec3d center = blockPos.toCenterPos();
                    if (Utils.squaredDistance(pX, pY, pZ, center.getX(), center.getY(),
                            center.getZ()) > rangeSq) {
                        return;
                    }

                    if (blockState.isAir() && sphereIncludeAir.get()) {
                        nearbyBlocks.add(blockPos.toImmutable());
                        return;
                    }

                    if (sphereListMode.get() == Nuker.ListMode.Whitelist
                            && !sphereWhitelist.get().contains(blockState.getBlock())) {
                        return;
                    }

                    if (sphereListMode.get() == Nuker.ListMode.Blacklist
                            && sphereBlacklist.get().contains(blockState.getBlock())) {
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
                                value.getZ() + 0.5) * (sortMode.get() == SortMode.Closest ? 1 : -1)));
            }

            if (nearbyBlocks.isEmpty()) {
                return;
            }

            int count = 0;
            for (BlockPos blockPos : nearbyBlocks) {
                if (count >= sphereBpd.get()) {
                    break;
                }

                count++;
                sendActionPacket(blockPos, sphereAction.get(), sphereDirection.get());
            }

            if (blocksBrokenMessage.get()) {
                ChatUtils.info("%s blocks broken.".formatted(count));
            }

            nearbyBlocks.clear();
        });
    }

    private void sendActionPacket(BlockPos pos, PlayerActionC2SPacket.Action action, Direction direction) {
        mc.getNetworkHandler().sendPacket(new PlayerActionC2SPacket(action, pos, direction));
    }

    private enum SuperNukerMode {
        MULTI_CUBE,
        SPHERE
    }
}
