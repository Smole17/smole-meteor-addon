package ru.smole.addon.feature;

import meteordevelopment.meteorclient.events.world.CollisionShapeEvent;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EntityTypeListSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.entity.SortPriority;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.EntityType;
import net.minecraft.util.shape.VoxelShapes;
import ru.smole.addon.SmoleAddon;

import java.util.Set;

public class NoClip extends Module {

    public NoClip() {
        super(SmoleAddon.CATEGORY, "NoClip", "No clip");
    }

    @EventHandler
    private void onCollision(CollisionShapeEvent event) {
        if (!event.state.getFluidState().isEmpty() || mc.player == null) return;
        if (event.pos.getY() >= mc.player.getPos().y) {
            event.shape = VoxelShapes.empty();
        }
    }
}
