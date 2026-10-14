package ru.smole.addon;

import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.commands.Commands;
import meteordevelopment.meteorclient.systems.hud.Hud;
import meteordevelopment.meteorclient.systems.hud.HudGroup;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Modules;
import net.minecraft.world.item.Items;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import ru.smole.addon.feature.*;
import ru.smole.addon.feature.boss.BossTimer;
import ru.smole.addon.feature.boss.BossTimerHud;
import ru.smole.addon.feature.farm.Farm;
import ru.smole.addon.feature.farm.FarmHud;
import ru.smole.addon.pathfinder.PathfinderWarmup;
import ru.smole.addon.protocol.DigPacketFilter;
import ru.smole.addon.proxy.DualClient;
import ru.smole.addon.proxy.DualClientCommand;
import ru.smole.addon.proxy.DualClientHud;

public class SmoleAddon extends MeteorAddon {

    public static final Logger LOG = LogManager.getLogger();
    public static final Category CATEGORY = new Category("Smole", () -> Items.TOTEM_OF_UNDYING.getDefaultInstance());
    public static final HudGroup HUD_GROUP = new HudGroup("Smole");

    @Override
    public void onInitialize() {
        LOG.info("Initializing Smole Meteor Addon");

        Modules.get().add(new RLAutoSell());
        Modules.get().add(new SuperNuker());
        Modules.get().add(new BetterMine());
        Modules.get().add(new NoRenderEntityWithTag());
        Modules.get().add(new OneAura());
        Modules.get().add(new RightAura());
        Modules.get().add(new AutoGGTrigger());
        Modules.get().add(new SmoleInstaMine());
        Modules.get().add(new EnchantedGensFishing());
        Modules.get().add(new AdvancedSpam());
        Modules.get().add(new CopyTitle());
        Modules.get().add(new AutoInventoryClick());
        Modules.get().add(new AutoChatCommand());
        Modules.get().add(new OPLegendsDungeonsPrestigeAbuse());
        Modules.get().add(new MeleeGiftAura());
        Modules.get().add(new WormAura());
        Modules.get().add(new SuperMiner());
        Modules.get().add(new AutoFyshForaging());
        Modules.get().add(new PetRNGFishing());
        Modules.get().add(new MinecrementAutoAbility());
        Modules.get().add(new OffhandRefill());
        Modules.get().add(new NoAttackDelay());
        Modules.get().add(new NoJumpDelay());
        Modules.get().add(new SmoleBot());
        Modules.get().add(new BossTimer());
        Modules.get().add(new Farm());
        Modules.get().add(new DualClient());

        Hud.get().register(BossTimerHud.INFO);
        Hud.get().register(FarmHud.INFO);
        Hud.get().register(DualClientHud.INFO);
        Commands.add(new DualClientCommand());

        // Sits on the send path, not in a module: SuperMiner, BetterMine,
        // SmoleInstaMine and SuperNuker all write digging packets and none of
        // them can see what the others already told the server about a position.
        DigPacketFilter.install();

        // Pre-JIT the SuperMiner A* stack off-thread so its first activation is
        // not paying cold class-load + interpreter cost (the toggle-to-fix cost).
        PathfinderWarmup.warmUpAsync();
    }

    @Override
    public void onRegisterCategories() {
        Modules.registerCategory(CATEGORY);
    }

    @Override
    public String getPackage() {
        return "ru.smole.addon";
    }
}
