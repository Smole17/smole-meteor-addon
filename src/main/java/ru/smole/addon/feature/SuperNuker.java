package ru.smole.addon.feature;

import lombok.val;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.world.Nuker;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.Block;
import net.minecraft.network.packet.c2s.play.PlayerActionC2SPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.mixin.hud.BossBarHudAccessor;
import ru.smole.addon.util.TextUtil;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

public class SuperNuker extends Module {
    
    public final static String ENCHANTED_MC_BOSS_BAR_BOSS_MESSAGE = "ʙᴏꜱꜱ ❤";
    
    public SuperNuker() {
        super(SmoleAddon.CATEGORY, "SuperNuker", "Super puper nuker");
    }
    
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgWhitelist = settings.createGroup("Whitelist");
    
    private final Setting<BlockPos> firstPoint = sgGeneral.add(new BlockPosSetting.Builder()
        .name("first-point")
        .defaultValue(BlockPos.ORIGIN)
        .build());
    private final Setting<BlockPos> secondPoint = sgGeneral.add(new BlockPosSetting.Builder()
        .name("second-point")
        .defaultValue(BlockPos.ORIGIN)
        .build());
    private final Setting<Integer> period = sgGeneral.add(new IntSetting.Builder()
        .name("period")
        .description("In ticks")
        .min(1)
        .defaultValue(60)
        .sliderRange(1, 300)
        .build());
    private final Setting<Boolean> ignoreBossTimeEnchantedMC = sgGeneral.add(new BoolSetting.Builder()
        .name("ignore-boss-time-enchantedmc")
        .defaultValue(false)
        .build()
    );
    private final Setting<Boolean> randomisedCube = sgGeneral.add(new BoolSetting.Builder()
        .name("randomised-cube")
        .defaultValue(false)
        .build()
    );
    private final Setting<Integer> bpd = sgGeneral.add(new IntSetting.Builder()
        .name("blocks-per-period")
        .min(1)
        .defaultValue(60)
        .sliderRange(1, 300)
        .visible(randomisedCube::get)
        .build());
    private final Setting<Boolean> reversed = sgGeneral.add(new BoolSetting.Builder()
        .name("reversed")
        .defaultValue(false)
        .visible(() -> !randomisedCube.get())
        .build()
    );
    private final Setting<PlayerActionC2SPacket.Action> action = sgGeneral.add(new EnumSetting.Builder<PlayerActionC2SPacket.Action>()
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
        .description("Notify about broken blocks")
        .defaultValue(false)
        .build()
    );
    private final Setting<Nuker.ListMode> listMode = sgWhitelist.add(new EnumSetting.Builder<Nuker.ListMode>()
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
    
    private int maxY;
    private int minY;
    private int ticksLeft;
    
    @Override
    public void onActivate() {
        if (randomisedCube.get()) return;
        
        maxY = Math.max(firstPoint.get().getY(), secondPoint.get().getY());
        minY = Math.min(firstPoint.get().getY(), secondPoint.get().getY());
    }
    
    @EventHandler
    public void onTick(TickEvent.Post event) {
        val bossBarHudAccessor = (BossBarHudAccessor) mc.inGameHud.getBossBarHud();
        
        if (ignoreBossTimeEnchantedMC.get() && bossBarHudAccessor.getBossBars()
            .values()
            .stream()
            .filter(Objects::nonNull)
            .anyMatch(clientBossBar -> TextUtil.uncolored(clientBossBar.getName().getString()).contains(ENCHANTED_MC_BOSS_BAR_BOSS_MESSAGE))
        ) return;
        
        if (randomisedCube.get()) tickRandomiseCube();
        else tickDefault();
    }
    
    private void tickDefault() {
        if (maxY < minY || (reversed.get() && minY > maxY)) {
            toggle();
            toggle();
            return;
        }
        
        if (--ticksLeft > 0) return;
        
        ticksLeft = period.get();
        
        val first = firstPoint.get().withY(reversed.get() ? minY : maxY);
        val second = secondPoint.get().withY(reversed.get() ? minY : maxY);
        
        val blocks = getBlocks(first, second)
            .filter(this::sendActionPacket)
            .count();
        
        if (blocksBrokenMessage.get()) ChatUtils.info("%s blocks broken".formatted(blocks));
        
        if (reversed.get()) minY += 1;
        else maxY -= 1;
    }
    
    private void tickRandomiseCube() {
        if (--ticksLeft > 0) return;
        
        ticksLeft = period.get();
        
        val first = firstPoint.get();
        val second = secondPoint.get();
        
        val blocks = getBlocks(first, second).collect(() -> new ArrayList<BlockPos>(),
            (objects, blockPos) -> objects.add(blockPos.mutableCopy()),
            ArrayList::addAll
        );
        
        Collections.shuffle(blocks);
        
        val blocksCounter = blocks
            .stream()
            .limit(bpd.get())
            .filter(this::sendActionPacket)
            .count();
        
        if (blocksBrokenMessage.get()) ChatUtils.info("%s blocks broken".formatted(blocksCounter));
    }
    
    private Stream<BlockPos> getBlocks(BlockPos first, BlockPos second) {
        return BlockPos.stream(first, second)
            .filter(pos -> {
                val blockState = mc.world.getBlockState(pos);
                
                if (blockState.isAir()) return includeAir.get();
                if (listMode.get() == Nuker.ListMode.Whitelist && !whitelist.get().contains(blockState.getBlock()))
                    return false;
                return listMode.get() != Nuker.ListMode.Blacklist || !blacklist.get().contains(blockState.getBlock());
            });
    }
    
    private boolean sendActionPacket(BlockPos pos) {
        mc.getNetworkHandler().sendPacket(new PlayerActionC2SPacket(action.get(), pos, direction.get()));
        return true;
    }
}
