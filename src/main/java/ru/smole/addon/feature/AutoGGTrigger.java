package ru.smole.addon.feature;

import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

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
            .description("Pattern to verify gg context.")
            .defaultValue("\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329 GG WAVE ACTIVATED!")
            .onChanged(v -> verifyTriggerPattern = Pattern.compile(v))
            .build()
    );

    private final Setting<String> ggTriggerMessage = sgGeneral.add(new StringSetting.Builder()
            .name("GG-trigger-message")
            .description("Pattern to define gg trigger.")
            .defaultValue("\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329 Congratulate them with 'gg'!")
            .onChanged(v -> ggTriggerPattern = Pattern.compile(v))
            .build()
    );

    private final Setting<String> ggMessage = sgGeneral.add(new StringSetting.Builder()
            .name("GG-message")
            .description("Message when it gets triggered.")
            .defaultValue("gg")
            .build()
    );

    private Pattern verifyTriggerPattern = Pattern.compile(verifyTriggerMessage.get());
    private Pattern ggTriggerPattern = Pattern.compile(ggTriggerMessage.get());

    private boolean verified;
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
        try {
            val msg = event.getMessage();
            if (msg == null) return;
            val raw = msg.getString();
            if (raw == null) return;
            val text = raw.trim();

            if (verifyTriggerPattern.matcher(text).find()) {
                verified = true;
                return;
            }

            if (!verified || !ggTriggerPattern.matcher(text).find()) return;

            val jitter = random.get();
            ticksLeft = delay.get() + (jitter > 0 ? ThreadLocalRandom.current().nextInt(jitter) : 0);
            timerTicking = true;
        } catch (Throwable ignored) {
            // Never let a throw escape a chat listener: Meteor reports listener exceptions
            // via ChatUtils.error, which posts to chat and re-enters ReceiveMessageEvent,
            // producing unbounded recursion and StackOverflowError.
        }
    }

    private void onTick() {
        if (!timerTicking || ticksLeft-- > 0) return;

        timerTicking = false;
        verified = false;

        ChatUtils.sendPlayerMsg(ggMessage.get());
    }
}
