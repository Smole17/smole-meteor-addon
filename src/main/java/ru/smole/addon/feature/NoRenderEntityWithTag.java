package ru.smole.addon.feature;

import java.util.Set;

import meteordevelopment.meteorclient.settings.EntityTypeListSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.modules.Module;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import ru.smole.addon.SmoleAddon;

public class NoRenderEntityWithTag extends Module {

    private final SettingGroup sgEntity = settings.createGroup("Entity");

    private final Setting<Set<EntityType<?>>> entities = sgEntity.add(new EntityTypeListSetting.Builder()
            .name("entities")
            .description("Disables rendering of selected entities.")
            .build()
    );
    private final Setting<String> nameTag = sgEntity.add(new StringSetting.Builder()
            .name("name-tag")
            .description("Name tag of entities to hide.")
            .build());

    public NoRenderEntityWithTag() {
        super(SmoleAddon.CATEGORY, "no-tagged-entity", "Disables entities with certain name tag.");
    }

    public boolean noEntity(Entity entity) {
        return isActive() && entities.get().contains(entity.getType())
            && entity.getCustomName().getString().contains(nameTag.get());
    }
}
