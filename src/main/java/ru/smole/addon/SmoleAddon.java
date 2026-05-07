package ru.smole.addon;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import meteordevelopment.meteorclient.addons.MeteorAddon;
import meteordevelopment.meteorclient.systems.modules.Category;
import meteordevelopment.meteorclient.systems.modules.Modules;
import net.minecraft.item.Items;
import ru.smole.addon.feature.AdvancedSpam;
import ru.smole.addon.feature.AutoGGTrigger;
import ru.smole.addon.feature.AutoInventoryClick;
import ru.smole.addon.feature.BetterMine;
import ru.smole.addon.feature.CopyTitle;
import ru.smole.addon.feature.EnchantedGensFishing;
import ru.smole.addon.feature.MeleeGiftAura;
import ru.smole.addon.feature.MinecrementAutoAbility;
import ru.smole.addon.feature.NoRenderEntityWithTag;
import ru.smole.addon.feature.OPLegendsDungeonsPrestigeAbuse;
import ru.smole.addon.feature.OneAura;
import ru.smole.addon.feature.PetRNGFishing;
import ru.smole.addon.feature.RLAutoSell;
import ru.smole.addon.feature.RightAura;
import ru.smole.addon.feature.SmoleInstaMine;
import ru.smole.addon.feature.SuperMiner;
import ru.smole.addon.feature.SuperNuker;

public class SmoleAddon extends MeteorAddon {

    public static final Logger LOG = LogManager.getLogger();
    public static final Category CATEGORY = new Category("Smole", Items.TOTEM_OF_UNDYING.getDefaultStack());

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
        Modules.get().add(new OPLegendsDungeonsPrestigeAbuse());
        Modules.get().add(new MeleeGiftAura());
        Modules.get().add(new SuperMiner());
        Modules.get().add(new PetRNGFishing());
        Modules.get().add(new MinecrementAutoAbility());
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
