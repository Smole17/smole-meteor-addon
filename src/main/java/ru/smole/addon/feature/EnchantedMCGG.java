package ru.smole.addon.feature;

import lombok.val;
import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;
import ru.smole.addon.SmoleAddon;

import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

public class EnchantedMCGG extends Module {

    private final static String GG_CHAT = "Congratulate them with 'gg'!";
    private final static String PURCHASE = "GG WAVE ACTIVATED!";

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Integer> delay = sgGeneral.add(new IntSetting.Builder()
            .name("delay")
            .description("The delay between specified messages in ticks.")
            .defaultValue(20)
            .min(0)
            .sliderMax(200)
            .build()
    );

    private final Setting<Integer> random = sgGeneral.add(new IntSetting.Builder()
            .name("randomise")
            .description("Add random delay")
            .defaultValue(30)
            .min(0)
            .sliderMax(200)
            .build()
    );

    private String pastPurchase = "";
    private int timer;
    private boolean timerTicking;

    public EnchantedMCGG() {
        super(SmoleAddon.CATEGORY, "EnchantedMC-GG", "Saying gg after somebody buying");
    }

    @Override
    public void onActivate() {
        timer = delay.get();
    }

    @EventHandler
    public void onTick(TickEvent.Post event) {
        onTick();
    }

    @EventHandler
    public void onChat(ReceiveMessageEvent event) {
        val text = event.getMessage().getString().trim();

        if (text.endsWith(PURCHASE)) {
            pastPurchase = text;
            return;
        }

        if (!pastPurchase.endsWith(PURCHASE) || !text.endsWith(GG_CHAT)) return;

        timer = delay.get() + ThreadLocalRandom.current().nextInt(random.get());
        timerTicking = true;
    }

    private void onTick() {
        if (!timerTicking || timer-- > 0) return;

        timerTicking = false;
        pastPurchase = "";

        ChatUtils.sendPlayerMsg("gg");
    }
}
