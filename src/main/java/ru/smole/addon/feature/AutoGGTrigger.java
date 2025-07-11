package ru.smole.addon.feature;

import lombok.val;
import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;
import ru.smole.addon.SmoleAddon;

import java.util.concurrent.ThreadLocalRandom;

public class AutoGGTrigger extends Module {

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
            .description("Add random delay.")
            .defaultValue(30)
            .min(0)
            .sliderMax(200)
            .build()
    );

    private final Setting<String> verifyTriggerMessage = sgGeneral.add(new StringSetting.Builder()
            .name("verify-trigger-message")
            .description("Message to verify gg context.")
            .defaultValue("\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329 GG WAVE ACTIVATED!")
            .build()
    );

    private final Setting<String> ggTriggerMessage = sgGeneral.add(new StringSetting.Builder()
            .name("GG-trigger-message")
            .description("Message to define gg trigger.")
            .defaultValue("\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329 Congratulate them with 'gg'!")
            .build()
    );

    private final Setting<String> ggMessage = sgGeneral.add(new StringSetting.Builder()
            .name("GG-message")
            .description("Message when it gets triggered.")
            .defaultValue("gg")
            .build()
    );


    private String pastPurchase = "";
    private int ticksLeft;
    private boolean timerTicking;

    public AutoGGTrigger() {
        super(SmoleAddon.CATEGORY, "Auto-GG-Trigger", "Saying gg after in gg waves.");
    }

    @Override
    public void onActivate() {
        ticksLeft = delay.get();
    }

    @EventHandler
    public void onTick(TickEvent.Post event) {
        onTick();
    }

    @EventHandler
    public void onChat(ReceiveMessageEvent event) {
        val text = event.getMessage().getString().trim();

        if (text.endsWith(verifyTriggerMessage.get())) {
            pastPurchase = text;
            return;
        }

        if (!pastPurchase.endsWith(verifyTriggerMessage.get()) || !text.endsWith(ggTriggerMessage.get())) return;

        ticksLeft = delay.get() + ThreadLocalRandom.current().nextInt(random.get());
        timerTicking = true;
    }

    private void onTick() {
        if (!timerTicking || ticksLeft-- > 0) return;

        timerTicking = false;
        pastPurchase = "";

        ChatUtils.sendPlayerMsg(ggMessage.get());
    }
}
