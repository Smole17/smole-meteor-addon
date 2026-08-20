package ru.smole.addon.feature;

import meteordevelopment.meteorclient.events.entity.player.StartBreakingBlockEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.ColorSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import ru.smole.addon.SmoleAddon;

public class SmoleInstaMine extends Module {

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgRender = settings.createGroup("Render");

    private final Setting<Integer> tickDelay = sgGeneral.add(new IntSetting.Builder()
            .name("delay")
            .description("The delay between breaks.")
            .defaultValue(0)
            .min(0)
            .sliderMax(20)
            .build()
    );

    private final Setting<Boolean> pick = sgGeneral.add(new BoolSetting.Builder()
            .name("only-pick")
            .description("Only tries to mine the block if you are holding a pickaxe.")
            .defaultValue(true)
            .build()
    );

    private final Setting<Boolean> swing = sgGeneral.add(new BoolSetting.Builder()
            .name("swing")
            .description("InteractionHand swinging.")
            .defaultValue(true)
            .build()
    );

    private final Setting<Boolean> rotate = sgGeneral.add(new BoolSetting.Builder()
            .name("rotate")
            .description("Faces the blocks being mined server side.")
            .defaultValue(true)
            .build()
    );

    // Render

    private final Setting<Boolean> render = sgRender.add(new BoolSetting.Builder()
            .name("render")
            .description("Renders a block overlay on the block being broken.")
            .defaultValue(true)
            .build()
    );

    private final Setting<ShapeMode> shapeMode = sgRender.add(new EnumSetting.Builder<ShapeMode>()
            .name("shape-mode")
            .description("How the shapes are rendered.")
            .defaultValue(ShapeMode.Both)
            .build()
    );

    private final Setting<SettingColor> sideColor = sgRender.add(new ColorSetting.Builder()
            .name("side-color")
            .description("The color of the sides of the blocks being rendered.")
            .defaultValue(new SettingColor(204, 0, 0, 10))
            .build()
    );

    private final Setting<SettingColor> lineColor = sgRender.add(new ColorSetting.Builder()
            .name("line-color")
            .description("The color of the lines of the blocks being rendered.")
            .defaultValue(new SettingColor(204, 0, 0, 255))
            .build()
    );

    private int ticks;

    private final BlockPos.MutableBlockPos blockPos = new BlockPos.MutableBlockPos(0, -1, 0);
    private Direction direction;

    public SmoleInstaMine() {
        super(SmoleAddon.CATEGORY, "smole-insta-mine", "Attempts to instantly mine blocks without filter.");
    }

    @Override
    public void onActivate() {
        ticks = 0;
        blockPos.set(0, -128, 0);
    }

    @EventHandler
    private void onStartBreakingBlock(StartBreakingBlockEvent event) {
        direction = event.direction;
        blockPos.set(event.blockPos);
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (ticks >= tickDelay.get()) {
            ticks = 0;

            // Park the target the moment its block is gone. Without this the module
            // kept re-sending STOP_DESTROY_BLOCK at the same position — at the default
            // delay of 0, twenty times a second, forever — and every one of those
            // after the first is what GrimAC reports as
            // "AirLiquidBreak ... block=air, type=FINISHED_DIGGING": its world copy
            // empties the position on the first finish, so each repeat is a break
            // aimed at air. The server had nothing left to do with them either.
            if (!targetStillBreakable()) blockPos.set(0, -128, 0);

            if (shouldMine()) {
                if (rotate.get()) {
                    Rotations.rotate(Rotations.getYaw(blockPos), Rotations.getPitch(blockPos), () -> mc.getConnection().send(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, blockPos, direction)));
                } else {
                    mc.getConnection().send(new ServerboundPlayerActionPacket(ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK, blockPos, direction));
                }

                if (swing.get()) mc.player.swing(InteractionHand.MAIN_HAND);

            }
        } else {
            ticks++;
        }
    }

    private boolean shouldMine() {
        if (blockPos.getY() == -128) return false;
        return !pick.get() || (mc.player.getMainHandItem().getItem() == Items.DIAMOND_PICKAXE || mc.player.getMainHandItem().getItem() == Items.NETHERITE_PICKAXE);
    }

    /** Whether the client still sees something at the target that a finish packet
     *  could plausibly break — not air, not a fluid, not bedrock. */
    private boolean targetStillBreakable() {
        if (mc.level == null || blockPos.getY() == -128) return false;
        BlockState state = mc.level.getBlockState(blockPos);
        return !state.isAir() && !state.liquid() && state.getDestroySpeed(mc.level, blockPos) != -1.0F;
    }

    @EventHandler
    private void onRender(Render3DEvent event) {
        if (!render.get() || !shouldMine()) return;
        event.renderer.box(blockPos, sideColor.get(), lineColor.get(), shapeMode.get(), 0);
    }
}