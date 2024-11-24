package ru.smole.addon.feature;

import lombok.val;
import meteordevelopment.meteorclient.settings.EntityTypeListSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.modules.Categories;
import meteordevelopment.meteorclient.systems.modules.Module;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.text.Text;
import ru.smole.addon.SmoleAddon;

import java.util.Set;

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
        super(SmoleAddon.CATEGORY, "no-entity-w-tag", "Disables entities with certain name tag.");
    }

    public boolean noEntity(Entity entity) {
        val textTag = Text.of(nameTag.get());

        return isActive() && entities.get().contains(entity.getType()) &&
                entity.hasCustomName() && entity.getCustomName().withoutStyle().stream().anyMatch(text -> text.contains(textTag));
    }
}
