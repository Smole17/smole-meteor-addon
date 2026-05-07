package ru.smole.addon.feature;

import java.util.regex.Pattern;

import lombok.val;
import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.network.packet.c2s.play.CloseHandledScreenC2SPacket;
import net.minecraft.screen.slot.SlotActionType;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.event.inventory.InventoryOpenEvent;
import ru.smole.addon.util.TextUtil;

public class OPLegendsDungeonsPrestigeAbuse extends Module {

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    public final Setting<String> rebirthTitle = sgGeneral.add(new StringSetting.Builder()
            .name("rebirth-title")
            .defaultValue("\uF3B6\uF3B7\uF768\uF3B0\uF3B1\uF3B3\uEA9E\uEAD8\uE8EE\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uF6F1\uF3B0\uF6F0\uF3B0\uE490\uF3B0\uE4CA\uF3B0\uF3B0\uEA9E\uEAD8\uEB37\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329\uE329REBIRTH\uF3B3\uF3B7\uEAD8\uEB37\uE329\uE329\uE329\uE329\uE329\uE329\uE329")
            .build()
    );

    public final Setting<Integer> slot = sgGeneral.add(new IntSetting.Builder()
            .name("slot")
            .min(0)
            .max(53)
            .sliderMax(53)
            .defaultValue(13)
            .build()
    );

    public final Setting<String> triggerMessage = sgGeneral.add(new StringSetting.Builder()
            .name("trigger-message")
            .defaultValue("EGGSPLOSION! \\(Eggsplosion\\)")
            .build()
    );

    public final Setting<String> command = sgGeneral.add(new StringSetting.Builder()
            .name("command")
            .defaultValue("/rebirth")
            .build()
    );

    public final Setting<Integer> delay = sgGeneral.add(new IntSetting.Builder()
            .name("delay")
            .min(0)
            .sliderMax(60)
            .defaultValue(27)
            .build()
    );

    public final Setting<Boolean> isCallClick = sgGeneral.add(new BoolSetting.Builder()
            .name("call-rebirth-inventory-click")
            .description("Click for you")
            .defaultValue(true)
            .build()
    );

    public final Setting<Boolean> isHidden = sgGeneral.add(new BoolSetting.Builder()
            .name("hidden")
            .description("Should hide an inventory.")
            .defaultValue(true)
            .visible(isCallClick::get)
            .build()
    );

    private double ticksLeft = -1;

    public OPLegendsDungeonsPrestigeAbuse() {
        super(SmoleAddon.CATEGORY, "OPLegends-dungeons-prestige-abuse", "Abuse prestige reset money with Eggsplosion enchant. You should toggle message notification on.");
    }

    @Override
    public void onActivate() {
        ticksLeft = -1;
    }

    @EventHandler
    public void onTick(TickEvent.Post event) {
        if (ticksLeft < 0 || ticksLeft-- > 0) return;

        ticksLeft = -1;
        ChatUtils.sendPlayerMsg(command.get());
    }

    @EventHandler
    private void onInventoryOpen(InventoryOpenEvent event) {
        if (!isCallClick.get()) return;

        val title = TextUtil.uncolored(event.getTitle().getString());

        if (!title.contains(rebirthTitle.get())) return;

        event.setHidden(isHidden.get());

        AutoInventoryClick.clickSlot(event.getSyncId(), slot.get(), 0, SlotActionType.PICKUP);

        mc.getNetworkHandler().sendPacket(new CloseHandledScreenC2SPacket(event.getSyncId()));
    }

    @EventHandler
    public void onChat(ReceiveMessageEvent event) {
        val text = event.getMessage().getString().trim();

        try {
            if (!Pattern.compile(triggerMessage.get()).matcher(text).matches()) return;

            ticksLeft = delay.get();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
