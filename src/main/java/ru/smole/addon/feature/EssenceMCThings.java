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

public class EssenceMCThings extends Module {
    
    private final static String PURCHASE = "GG Wave started!";
    private final static String GG_CHAT = "Show some love by typing 'gg' in chat!";
    private final static String WELCOME_REGEX = "^Type '/ᴡᴇʟᴄᴏᴍᴇ' for \\w+ to receive a free Cloud Key$";
    
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    
    private final Setting<Integer> ggDelay = sgGeneral.add(new IntSetting.Builder()
        .name("gg-delay")
        .description("The delay between specified messages in ticks.")
        .defaultValue(20)
        .min(0)
        .sliderMax(200)
        .build()
    );
    
    private final Setting<Integer> ggRandom = sgGeneral.add(new IntSetting.Builder()
        .name("gg-randomise")
        .description("Add random delay")
        .defaultValue(30)
        .min(0)
        .sliderMax(200)
        .build()
    );
    
    private final Setting<Integer> welcomeDelay = sgGeneral.add(new IntSetting.Builder()
        .name("welcome-delay")
        .description("The delay between specified messages in ticks.")
        .defaultValue(20)
        .min(0)
        .sliderMax(200)
        .build()
    );
    
    private final Setting<Integer> welcomeRandom = sgGeneral.add(new IntSetting.Builder()
        .name("welcome-randomise")
        .description("Add random delay")
        .defaultValue(30)
        .min(0)
        .sliderMax(200)
        .build()
    );
    
    private String pastPurchase = "";
    private int ggTimer;
    private boolean ggTimerTicking;
    private int welcomeTimer;
    private boolean welcomeTimerTicking;
    
    public EssenceMCThings() {
        super(SmoleAddon.CATEGORY, "essenceMC-things", "Typing gg or /welcome after an event happen");
    }
    
    @Override
    public void onActivate() {
        ggTimer = ggDelay.get();
        welcomeTimer = welcomeDelay.get();
    }
    
    @EventHandler
    public void onTick(TickEvent.Post event) {
        onTick();
    }
    
    @EventHandler
    public void onChat(ReceiveMessageEvent event) {
        val text = event.getMessage().getString().trim();
        
        if (text.matches(WELCOME_REGEX)) {
            welcomeTimer = welcomeDelay.get() + ThreadLocalRandom.current().nextInt(welcomeRandom.get());
            welcomeTimerTicking = true;
            
            return;
        }
        
        if (text.endsWith(PURCHASE)) {
            pastPurchase = text;
            return;
        }
        
        if (!pastPurchase.endsWith(PURCHASE) || !text.endsWith(GG_CHAT)) return;
        
        ggTimer = ggDelay.get() + ThreadLocalRandom.current().nextInt(ggRandom.get());
        ggTimerTicking = true;
    }
    
    private void onTick() {
        if (ggTimerTicking && ggTimer-- <= 0) {
            ggTimerTicking = false;
            pastPurchase = "";
            
            ChatUtils.sendPlayerMsg("gg");
        }
        
        if (welcomeTimerTicking && welcomeTimer-- <= 0) {
            welcomeTimerTicking = false;
            
            ChatUtils.sendPlayerMsg("/welcome");
        }
    }
}
