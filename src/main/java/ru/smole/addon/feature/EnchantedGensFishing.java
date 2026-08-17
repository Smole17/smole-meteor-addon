package ru.smole.addon.feature;

import meteordevelopment.meteorclient.events.meteor.KeyInputEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.Utils;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.world.item.Items;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.event.chat.NewOverlayMessageEvent;

public class EnchantedGensFishing extends Module {
    
    private final static String CATCH_IT = "REEL IN YOUR FISH TO CATCH IT!";
    
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    
    // General
    
    private final Setting<Boolean> autoCast = sgGeneral.add(new BoolSetting.Builder()
        .name("auto-cast")
        .description("Automatically casts when not fishing.")
        .defaultValue(true)
        .build()
    );
    
    private final Setting<Integer> ticksAutoCast = sgGeneral.add(new IntSetting.Builder()
        .name("ticks-auto-cast")
        .description("The amount of ticks to wait before recasting automatically.")
        .defaultValue(10)
        .min(0)
        .sliderMax(60)
        .build()
    );
    
    private final Setting<Integer> ticksCatch = sgGeneral.add(new IntSetting.Builder()
        .name("catch-delay")
        .description("The amount of ticks to wait before catching the fish.")
        .defaultValue(6)
        .min(0)
        .sliderMax(60)
        .build()
    );
    
    private final Setting<Integer> ticksThrow = sgGeneral.add(new IntSetting.Builder()
        .name("throw-delay")
        .description("The amount of ticks to wait before throwing the bobber.")
        .defaultValue(14)
        .min(0)
        .sliderMax(60)
        .build()
    );
    
    private final Setting<Boolean> antiBreak = sgGeneral.add(new BoolSetting.Builder()
        .name("anti-break")
        .description("Prevents fishing rod from being broken.")
        .defaultValue(false)
        .build()
    );
    
    private boolean ticksEnabled;
    private int ticksToRightClick;
    private int ticksData;
    
    private int autoCastTimer;
    private boolean autoCastEnabled;
    
    private int autoCastCheckTimer;
    
    public EnchantedGensFishing() {
        super(SmoleAddon.CATEGORY, "enchantedMC-gens-auto-fish", "Automatically fishes for you on EnchantedMC gens.");
    }
    
    @Override
    public void onActivate() {
        ticksEnabled = false;
        autoCastEnabled = false;
        autoCastCheckTimer = 0;
    }
    
    @EventHandler
    private void onPlayReceiveReel(NewOverlayMessageEvent event) {
        if (!event.getMessage().getString().equals(CATCH_IT)) return;
        
        ticksEnabled = true;
        ticksToRightClick = ticksCatch.get();
        ticksData = 0;
    }
    
    @EventHandler
    private void onTick(TickEvent.Post event) {
        // Auto cast
        if (autoCastCheckTimer <= 0) {
            autoCastCheckTimer = 30;
            
            if (autoCast.get() && !ticksEnabled && !autoCastEnabled && mc.player.fishing == null && hasFishingRod()) {
                autoCastTimer = 0;
                autoCastEnabled = true;
            }
        } else {
            autoCastCheckTimer--;
        }
        
        // Check for auto cast timer
        if (autoCastEnabled) {
            autoCastTimer++;
            
            if (autoCastTimer > ticksAutoCast.get()) {
                autoCastEnabled = false;
                Utils.rightClick();
            }
        }
        
        // Handle logic
        if (ticksEnabled && ticksToRightClick <= 0) {
            if (ticksData == 0) {
                Utils.rightClick();
                ticksToRightClick = ticksThrow.get();
                ticksData = 1;
            } else if (ticksData == 1) {
                Utils.rightClick();
                ticksEnabled = false;
            }
        }
        
        ticksToRightClick--;
    }
    
    @EventHandler
    private void onKey(KeyInputEvent event) {
        if (mc.options.keyUse.isDown()) ticksEnabled = false;
    }
    
    private boolean hasFishingRod() {
        return InvUtils.swap(InvUtils.findInHotbar(itemStack -> itemStack.getItem() == Items.FISHING_ROD && (!antiBreak.get() || itemStack.getDamageValue() < itemStack.getMaxDamage() - 1)).slot(), false);
    }
}
