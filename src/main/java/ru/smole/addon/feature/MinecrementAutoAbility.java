package ru.smole.addon.feature;

import java.util.Arrays;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import ru.smole.addon.SmoleAddon;

public class MinecrementAutoAbility extends Module {

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean>[] enabled;
    private final Setting<Double>[] cooldown;

    private final long[] lastFiredMs = new long[7];

    @SuppressWarnings("unchecked")
    public MinecrementAutoAbility() {
        super(
            SmoleAddon.CATEGORY,
            "minecrement-auto-ability",
            "Automatically activates Minecrement abilities by cycling hotbar slots 1-6."
        );

        enabled = new Setting[7];
        cooldown = new Setting[7];

        for (int n = 1; n <= 6; n++) {
            final int slot = n;

            enabled[slot] = sgGeneral.add(new BoolSetting.Builder()
                .name("slot-" + slot + "-enabled")
                .description("Auto-fire hotbar slot " + slot + ".")
                .defaultValue(false)
                .build()
            );

            cooldown[slot] = sgGeneral.add(new DoubleSetting.Builder()
                .name("slot-" + slot + "-cooldown")
                .description("Cooldown in seconds for slot " + slot + ".")
                .defaultValue(10.0)
                .min(0.1).max(600.0)
                .sliderRange(0.1, 120.0)
                .visible(() -> enabled[slot].get())
                .build()
            );
        }
    }

    @Override
    public void onActivate() {
        Arrays.fill(lastFiredMs, 0L);
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.world == null) return;

        long now = System.currentTimeMillis();

        for (int n = 1; n <= 6; n++) {
            if (!enabled[n].get()) continue;

            long cooldownMs = (long) (cooldown[n].get() * 1000.0);
            if (now - lastFiredMs[n] < cooldownMs) continue;

            mc.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(n));
            lastFiredMs[n] = now;
            break;
        }
    }
}
