package ru.smole.addon.feature;

import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.BlockListSetting;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.ColorSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.KeybindSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.entity.SortPriority;
import meteordevelopment.meteorclient.utils.entity.TargetUtils;
import meteordevelopment.meteorclient.utils.misc.Keybind;
import meteordevelopment.meteorclient.utils.misc.input.KeyAction;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.utils.render.RenderUtils;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.meteorclient.utils.world.BlockUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.decoration.DisplayEntity.TextDisplayEntity;
import net.minecraft.entity.decoration.DisplayEntity.TextDisplayEntity.Data;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket.Action;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.GameMode;
import net.minecraft.world.RaycastContext;
import ru.smole.addon.SmoleAddon;

public class CubeCloudNuker extends Module {

    public static final Pattern BLOCK_HEALTH_PATTEN = Pattern
            .compile("\\[LV\\.\\d+](?:\\n\\[.+])?\\n.+❤");

    // Groups
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgWhitelist = settings.createGroup("Whitelist");
    private final SettingGroup sgRender = settings.createGroup("Render");

    // Shape & mode
    private final Setting<Shape> shape = sgGeneral.add(new EnumSetting.Builder<Shape>()
            .name("shape").description("Region shape.")
            .defaultValue(Shape.Sphere).build());
    private final Setting<Mode> mode = sgGeneral.add(new EnumSetting.Builder<Mode>()
            .name("mode").description("Special mining mode.")
            .defaultValue(Mode.Flatten).build());
    private final Setting<Double> range = sgGeneral.add(new DoubleSetting.Builder()
            .name("range").description("Range for sphere/uniform cube.")
            .defaultValue(5.0).min(0).sliderMax(6)
            .visible(() -> shape.get() != Shape.Cube).build());

    // Directional cube ranges
    private final Setting<Integer> range_up = sgGeneral.add(
            new IntSetting.Builder().name("up").defaultValue(1).min(0)
                    .visible(() -> shape.get() == Shape.Cube).build());
    private final Setting<Integer> range_down = sgGeneral.add(
            new IntSetting.Builder().name("down").defaultValue(1).min(0)
                    .visible(() -> shape.get() == Shape.Cube).build());
    private final Setting<Integer> range_left = sgGeneral.add(
            new IntSetting.Builder().name("left").defaultValue(1).min(0)
                    .visible(() -> shape.get() == Shape.Cube).build());
    private final Setting<Integer> range_right = sgGeneral.add(
            new IntSetting.Builder().name("right").defaultValue(1).min(0)
                    .visible(() -> shape.get() == Shape.Cube).build());
    private final Setting<Integer> range_forward = sgGeneral.add(
            new IntSetting.Builder().name("forward").defaultValue(1).min(0)
                    .visible(() -> shape.get() == Shape.Cube).build());
    private final Setting<Integer> range_back = sgGeneral.add(
            new IntSetting.Builder().name("back").defaultValue(1).min(0)
                    .visible(() -> shape.get() == Shape.Cube).build());

    // Other general settings
    private final Setting<Double> wallsRange = sgGeneral.add(new DoubleSetting.Builder()
            .name("walls-range").description("Max range through walls.")
            .defaultValue(5.0).min(0).sliderMax(6).build());
    private final Setting<Integer> delay = sgGeneral.add(new IntSetting.Builder()
            .name("delay").description("Delay (ticks) between batches.")
            .defaultValue(0).min(0).build());
    private final Setting<Integer> maxBlocksPerTick = sgGeneral.add(new IntSetting.Builder()
            .name("max-blocks-per-tick").description("Max new blocks per tick.")
            .defaultValue(2).min(1).build());
    private final Setting<SortMode> sortMode = sgGeneral.add(new EnumSetting.Builder<SortMode>()
            .name("sort-mode").description("Candidate ordering.")
            .defaultValue(SortMode.Closest).build());
    private final Setting<Boolean> suitableTools = sgGeneral.add(new BoolSetting.Builder()
            .name("only-suitable-tools").description("Require suitable tool.")
            .defaultValue(false).build());
    private final Setting<Boolean> interact = sgGeneral.add(new BoolSetting.Builder()
            .name("interact").description("Interact instead of break.")
            .defaultValue(false).build());
    private final Setting<Boolean> packetMine = sgGeneral.add(new BoolSetting.Builder()
            .name("packet-mine").description("Send start & stop packets.")
            .defaultValue(true).build());
    private final Setting<Boolean> rotate = sgGeneral.add(new BoolSetting.Builder()
            .name("rotate").description("Rotate to first block.")
            .defaultValue(false).build());
    private final Setting<Boolean> swing = sgGeneral.add(new BoolSetting.Builder()
            .name("swing").description("Swing hand.")
            .defaultValue(false).build());

    // Whitelist / Blacklist
    private final Setting<Boolean> clearOnLimit = sgWhitelist.add(new BoolSetting.Builder()
            .name("clear-on-limit")
            .description(
                    "If tick limit reached, allow retry next tick by forgetting processed blocks still present.")
            .defaultValue(true)
            .build());
    private final Setting<Integer> maxTracked = sgWhitelist.add(new IntSetting.Builder()
            .name("max-tracked").description("Remembered block states (avoid repeats).")
            .defaultValue(2048).min(1).sliderRange(128, 8192).build());
    private final Setting<ListMode> listMode = sgWhitelist.add(new EnumSetting.Builder<ListMode>()
            .name("list-mode").description("Whitelist or blacklist.")
            .defaultValue(ListMode.Whitelist).build());
    private final Setting<List<Block>> blacklist = sgWhitelist.add(new BlockListSetting.Builder()
            .name("blacklist").description("Blocks to skip.")
            .visible(() -> listMode.get() == ListMode.Blacklist).build());
    private final Setting<List<Block>> whitelist = sgWhitelist.add(new BlockListSetting.Builder()
            .name("whitelist").description("Blocks to include.")
            .defaultValue(Blocks.BARRIER)
            .visible(() -> listMode.get() == ListMode.Whitelist).build());
    private final Setting<Keybind> selectBlockBind = sgWhitelist.add(new KeybindSetting.Builder()
            .name("select-block-bind").description("Toggle targeted block in list.")
            .defaultValue(Keybind.none()).build());
    private final Setting<Boolean> ignoreHardness = sgWhitelist.add(new BoolSetting.Builder()
            .name("ignore-hardness").description("Ignore hardness checks.")
            .defaultValue(true).build());

    // Render settings
    private final Setting<Boolean> enableRenderBounding = sgRender.add(new BoolSetting.Builder()
            .name("bounding-box").description("Render cube bounds (Cube shape).")
            .defaultValue(true).build());
    private final Setting<ShapeMode> shapeModeBox = sgRender.add(
            new EnumSetting.Builder<ShapeMode>()
                    .name("box-shape-mode").defaultValue(ShapeMode.Both).build());
    private final Setting<SettingColor> sideColorBox = sgRender.add(new ColorSetting.Builder()
            .name("box-side-color").defaultValue(new SettingColor(16, 106, 144, 100)).build());
    private final Setting<SettingColor> lineColorBox = sgRender.add(new ColorSetting.Builder()
            .name("box-line-color").defaultValue(new SettingColor(16, 106, 144, 255)).build());
    private final Setting<Boolean> enableRenderTargets = sgRender.add(new BoolSetting.Builder()
            .name("targets").description("Render targets this tick.")
            .defaultValue(true).build());
    private final Setting<ShapeMode> shapeModeTargets = sgRender.add(
            new EnumSetting.Builder<ShapeMode>()
                    .name("target-shape-mode").defaultValue(ShapeMode.Both)
                    .visible(enableRenderTargets::get).build());
    private final Setting<SettingColor> sideColorTarget = sgRender.add(new ColorSetting.Builder()
            .name("target-side-color").defaultValue(new SettingColor(255, 0, 0, 80))
            .visible(enableRenderTargets::get).build());
    private final Setting<SettingColor> lineColorTarget = sgRender.add(new ColorSetting.Builder()
            .name("target-line-color").defaultValue(new SettingColor(255, 0, 0, 255))
            .visible(enableRenderTargets::get).build());

    public CubeCloudNuker() {
        super(SmoleAddon.CATEGORY, "CubeCloud-nuker",
                "Break each block state once with Nuker settings.");
    }

    // State tracking
    private final LinkedHashMap<BlockPos, BlockState> attempted = new LinkedHashMap<>();
    private final List<BlockPos> currentTargets = new ArrayList<>();
    private final Set<BlockPos> interactedSet = new ObjectOpenHashSet<>();
    private BlockPos primary;
    private int timer = 0; // delay counter
    private int noBlockTimer = 0;
    private final BlockPos.Mutable pos1 = new BlockPos.Mutable();
    private final BlockPos.Mutable pos2 = new BlockPos.Mutable();

    @Override
    public void onDeactivate() {
        attempted.clear();
        currentTargets.clear();
        interactedSet.clear();
        primary = null;
        timer = 0;
        noBlockTimer = 0;
    }

    // Rendering
    @EventHandler
    private void onRender(Render3DEvent e) {
        if (enableRenderBounding.get() && shape.get() == Shape.Cube) {
            int minX = Math.min(pos1.getX(), pos2.getX());
            int minY = Math.min(pos1.getY(), pos2.getY());
            int minZ = Math.min(pos1.getZ(), pos2.getZ());
            int maxX = Math.max(pos1.getX(), pos2.getX());
            int maxY = Math.max(pos1.getY(), pos2.getY());
            int maxZ = Math.max(pos1.getZ(), pos2.getZ());
            e.renderer.box(minX, minY, minZ, maxX, maxY, maxZ, sideColorBox.get(),
                    lineColorBox.get(), shapeModeBox.get(), 0);
        }
        if (enableRenderTargets.get()) {
            for (BlockPos bp : currentTargets) {
                RenderUtils.renderTickingBlock(bp, sideColorTarget.get(), lineColorTarget.get(),
                        shapeModeTargets.get(), 0, 8, true, false);
            }
        }
    }

    // Input for list toggle
    @EventHandler
    private void onKey(meteordevelopment.meteorclient.events.meteor.KeyEvent e) {
        if (e.action == KeyAction.Press) {
            toggleTargeted();
        }
    }

    @EventHandler
    private void onMouse(meteordevelopment.meteorclient.events.meteor.MouseButtonEvent e) {
        if (e.action == KeyAction.Press) {
            toggleTargeted();
        }
    }

    // Tick logic
    @EventHandler
    private void onTick(TickEvent.Pre e) {
        if (mc.player == null || mc.world == null) {
            return;
        }

        if (!mc.player.isAlive() || PlayerUtils.getGameMode() == GameMode.SPECTATOR) {
            return;
        }

        cleanupAttempted();
        if (timer > 0) {
            timer--;
            return;
        }

        currentTargets.clear();
        var candidates = collectCandidates();
        if (candidates.isEmpty()) {
            if (noBlockTimer++ >= delay.get()) {
                timer = 0;
            } // stay ready
            return;
        } else {
            noBlockTimer = 0;
        }

        sortCandidates(candidates);

        int limit = maxBlocksPerTick.get();
        int i = 0;
        List<BlockPos> processedThisTick = new ArrayList<>();
        for (BlockPos pos : candidates) {
            if (i >= limit) {
                break;
            }
            BlockState st = mc.world.getBlockState(pos);
            if (rotate.get() && i == 0) {
                Rotations.rotate(Rotations.getYaw(pos), Rotations.getPitch(pos),
                        () -> act(pos, st));
            } else {
                act(pos, st);
            }
            processedThisTick.add(pos.toImmutable());
            currentTargets.add(pos);
            primary = pos;
            i++;
        }
        // If we hit the cap and setting enabled, forget processed blocks that are still not air so they can be attempted again next tick.
        if (i >= limit && clearOnLimit.get()) {
            for (BlockPos p : processedThisTick) {
                if (mc.world != null && !mc.world.getBlockState(p).isAir()) {
                    attempted.remove(p);
                }
            }
        }

        if (delay.get() > 0) {
            timer = delay.get();
        }
    }

    private void cleanupAttempted() {
        if (attempted.isEmpty() || mc.world == null) {
            return;
        }
        List<BlockPos> posses = new ArrayList<>();

        attempted.entrySet().removeIf(entry -> {
            BlockPos blockPos = entry.getKey();
            BlockState blockState = mc.world.getBlockState(blockPos);

            return blockState.isAir();
        });

    }

    private void act(BlockPos pos, BlockState state) {
        if (interact.get()) {
            BlockUtils.interact(
                    new BlockHitResult(pos.toCenterPos(), BlockUtils.getDirection(pos), pos, true),
                    Hand.MAIN_HAND, swing.get());
            interactedSet.add(pos.toImmutable());
        } else {
            breakBlock(pos);
        }
        attempted.put(pos.toImmutable(), state);
        trimAttempted();
    }

    private List<BlockPos> collectCandidates() {
        ArrayList<BlockPos> list = new ArrayList<>();
        double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();
        BlockPos playerPos = mc.player.getBlockPos();
        double r = range.get();
        if (shape.get() == Shape.UniformCube) {
            r = Math.round(r);
        }
        double rSq = r * r;

        setupBounds(px, py, pz);
        int minX = Math.min(pos1.getX(), pos2.getX());
        int maxX = Math.max(pos1.getX(), pos2.getX());
        int minY = Math.min(pos1.getY(), pos2.getY());
        int maxY = Math.max(pos1.getY(), pos2.getY());
        int minZ = Math.min(pos1.getZ(), pos2.getZ());
        int maxZ = Math.max(pos1.getZ(), pos2.getZ());

        for (int x = minX; x <= maxX; x++) {
            for (int y = minY; y <= maxY; y++) {
                for (int z = minZ; z <= maxZ; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    Vec3d c = pos.toCenterPos();

                    switch (shape.get()) {
                        case Sphere -> {
                            if (Utils.squaredDistance(px, py, pz, c.x, c.y, c.z) > rSq) {
                                continue;
                            }
                        }
                        case UniformCube -> {
                            if (chebyshevDist(playerPos.getX(), playerPos.getY(), playerPos.getZ(),
                                    x, y, z) >= r) {
                                continue;
                            }
                        }
                        case Cube -> {
                        }
                    }
                    if (mode.get() == Mode.Flatten && y + 0.5 < py) {
                        continue;
                    }
                    BlockState st = mc.world.getBlockState(pos);
                    if (st == null) {
                        continue;
                    }

                    if (st.isAir()) {
                        BlockPos blockPos = pos.add(0, 1, 0).toImmutable();
                        Vec3d centerPos = blockPos.toCenterPos();

                        TextDisplayEntity found = (TextDisplayEntity) TargetUtils.get(
                                entity -> entity.getType() == EntityType.TEXT_DISPLAY
                                        && entity.getBlockPos().toCenterPos()
                                        .equals(centerPos),
                                SortPriority.LowestDistance);

                        if (found != null) {
                            Data data = found.getData();
                            if (data == null) {
                                continue;
                            }

                            String text = data.text().getString();
                            if (!BLOCK_HEALTH_PATTEN.matcher(text).matches()) {
                                continue;
                            }

                            list.add(blockPos.add(0, -1, 0));
                        }
                        continue;
                    }

                    if (mode.get() == Mode.Smash && st.getHardness(mc.world, pos) != 0) {
                        continue;
                    }

                    if (suitableTools.get() && !interact.get() && !mc.player.getMainHandStack()
                            .isSuitableFor(st)) {
                        continue;
                    }
                    if (!ignoreHardness.get() && !BlockUtils.canBreak(pos, st) && !interact.get()) {
                        continue;
                    }
                    if (isOutOfRange(pos)) {
                        continue;
                    }
                    Block b = st.getBlock();
                    if (listMode.get() == ListMode.Whitelist && !whitelist.get().contains(b)) {
                        continue;
                    }
                    if (listMode.get() == ListMode.Blacklist && blacklist.get().contains(b)) {
                        continue;
                    }
                    if (interact.get() && interactedSet.contains(pos)) {
                        continue;
                    }
                    BlockState prev = attempted.get(pos);
                    if (prev != null && prev == st) {
                        continue; // already processed exact state
                    }
                    list.add(pos.toImmutable());
                }
            }
        }
        return list;
    }

    private void sortCandidates(List<BlockPos> list) {
        if (sortMode.get() == SortMode.None) {
            return;
        }
        double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();
        switch (sortMode.get()) {
            case TopDown -> list.sort(Comparator.comparingInt(BlockPos::getY).reversed());
            case Closest, Furthest -> list.sort(Comparator.comparingDouble(
                    p -> Utils.squaredDistance(px, py, pz, p.getX() + 0.5, p.getY() + 0.5,
                            p.getZ() + 0.5) * (sortMode.get() == SortMode.Closest ? 1 : -1)));
            case None -> {
            }
        }
    }

    private void setupBounds(double pX, double pY, double pZ) {
        if (shape.get() != Shape.Cube) {
            double r = range.get();
            int ir = (int) Math.ceil(r);
            pos1.set(Math.floor(pX) - ir, Math.floor(pY) - ir, Math.floor(pZ) - ir);
            pos2.set(Math.floor(pX) + ir, Math.floor(pY) + ir, Math.floor(pZ) + ir);
            if (shape.get() == Shape.UniformCube && mode.get() == Mode.Flatten) {
                pos1.setY((int) Math.floor(pY + 0.5));
            }
            return;
        }
        double pX_ = pX, pY_ = pY, pZ_ = pZ;
        Direction dir = mc.player.getHorizontalFacing();
        switch (dir) {
            case SOUTH -> {
                pZ_ += 1;
                pX_ += 1;
                pos1.set(pX_ - (range_right.get() + 1), Math.ceil(pY_) - range_down.get(),
                        pZ_ - (range_back.get() + 1));
                pos2.set(pX_ + range_left.get(), Math.ceil(pY_ + range_up.get() + 1),
                        pZ_ + range_forward.get());
            }
            case WEST -> {
                pos1.set(pX_ - range_forward.get(), Math.ceil(pY_) - range_down.get(),
                        pZ_ - range_right.get());
                pos2.set(pX_ + range_back.get() + 1, Math.ceil(pY_ + range_up.get() + 1),
                        pZ_ + range_left.get() + 1);
            }
            case NORTH -> {
                pX_ += 1;
                pZ_ += 1;
                pos1.set(pX_ - (range_left.get() + 1), Math.ceil(pY_) - range_down.get(),
                        pZ_ - (range_forward.get() + 1));
                pos2.set(pX_ + range_right.get(), Math.ceil(pY_ + range_up.get() + 1),
                        pZ_ + range_back.get());
            }
            case EAST -> {
                pX_ += 1;
                pos1.set(pX_ - (range_back.get() + 1), Math.ceil(pY_) - range_down.get(),
                        pZ_ - range_left.get());
                pos2.set(pX_ + range_forward.get(), Math.ceil(pY_ + range_up.get() + 1),
                        pZ_ + range_right.get() + 1);
            }
        }
        if (mode.get() == Mode.Flatten) {
            pos1.setY((int) Math.floor(pY_ + 0.5));
        }
    }

    private boolean isOutOfRange(BlockPos pos) {
        Vec3d tgt = pos.toCenterPos();
        RaycastContext ctx = new RaycastContext(mc.player.getEyePos(), tgt,
                RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, mc.player);
        BlockHitResult res = mc.world.raycast(ctx);
        if (res == null || !res.getBlockPos().equals(pos)) {
            return !PlayerUtils.isWithin(tgt, wallsRange.get());
        }
        return false;
    }

    private void breakBlock(BlockPos pos) {
        if (packetMine.get()) {
            var dir = BlockUtils.getDirection(pos);
            mc.getNetworkHandler().sendPacket(
                    new PlayerActionC2SPacket(Action.START_DESTROY_BLOCK, pos,
                            dir));
        } else {
            BlockUtils.breakBlock(pos, swing.get());
        }
    }

    private void trimAttempted() {
        int max = maxTracked.get();
        if (attempted.size() <= max) {
            return;
        }
        var it = attempted.entrySet().iterator();
        while (attempted.size() > max / 2 && it.hasNext()) {
            it.next();
            it.remove();
        }
    }

    private void toggleTargeted() {
        if (!selectBlockBind.get().isPressed() || mc.currentScreen != null) {
            return;
        }
        HitResult hr = mc.crosshairTarget;
        if (hr == null || hr.getType() != HitResult.Type.BLOCK) {
            return;
        }
        BlockPos pos = ((BlockHitResult) hr).getBlockPos();
        Block b = mc.world.getBlockState(pos).getBlock();
        List<Block> list = listMode.get() == ListMode.Whitelist ? whitelist.get() : blacklist.get();
        if (list.contains(b)) {
            list.remove(b);
        } else {
            list.add(b);
        }
    }

    @Override
    public String getInfoString() {
        return primary == null ? null
                : primary.getX() + "," + primary.getY() + "," + primary.getZ();
    }

    // Enums
    public enum ListMode {Whitelist, Blacklist}

    public enum Mode {All, Flatten, Smash}

    public enum SortMode {None, Closest, Furthest, TopDown}

    public enum Shape {Cube, UniformCube, Sphere}

    public static int chebyshevDist(int x1, int y1, int z1, int x2, int y2, int z2) {
        int dX = Math.abs(x2 - x1);
        int dY = Math.abs(y2 - y1);
        int dZ = Math.abs(z2 - z1);
        return Math.max(Math.max(dX, dY), dZ);
    }
}
