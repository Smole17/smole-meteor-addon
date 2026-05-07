package ru.smole.addon.feature;

import java.util.Set;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EntityTypeListSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.entity.EntityUtils;
import meteordevelopment.meteorclient.utils.entity.SortPriority;
import meteordevelopment.meteorclient.utils.entity.TargetUtils;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.LivingEntity;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.world.GameMode;
import ru.smole.addon.SmoleAddon;

public class OneAura extends Module {

    private final SettingGroup sgTargeting = settings.createGroup("Targeting");
    private final SettingGroup sgAnimation = settings.createGroup("Animation");

    // Targeting

    private final Setting<Set<EntityType<?>>> entities = sgTargeting.add(new EntityTypeListSetting.Builder()
            .name("entities")
            .description("Entities to attack.")
            .onlyAttackable()
            .defaultValue(EntityType.PLAYER)
            .build()
    );

    private final Setting<SortPriority> priority = sgTargeting.add(new EnumSetting.Builder<SortPriority>()
            .name("priority")
            .description("How to filter targets within range.")
            .defaultValue(SortPriority.ClosestAngle)
            .build()
    );

    private final Setting<Double> range = sgTargeting.add(new DoubleSetting.Builder()
            .name("range")
            .description("The maximum range the entity can be to attack it.")
            .defaultValue(4.5)
            .min(0)
            .sliderMax(6)
            .build()
    );

    private final Setting<Double> wallsRange = sgTargeting.add(new DoubleSetting.Builder()
            .name("walls-range")
            .description("The maximum range the entity can be attacked through walls.")
            .defaultValue(3.5)
            .min(0)
            .sliderMax(6)
            .build()
    );

    private final Setting<Boolean> ignoreWithoutCustomName = sgTargeting.add(new BoolSetting.Builder()
            .name("ignore-without-custom-name")
            .description("Ignore entities without custom name.")
            .build()
    );
    
    private final Setting<Boolean> swingHand = sgAnimation.add(new BoolSetting.Builder()
            .name("swing-hand")
            .description("Swing hand.")
            .build()
    );

    public OneAura() {
        super(SmoleAddon.CATEGORY, "one-aura", "KillAura but killing only one and only once");
    }

    private Entity primary;
    private Entity previousPrimary;

    @Override
    public void onDeactivate() {
        primary = null;
        previousPrimary = null;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (!mc.player.isAlive() || PlayerUtils.getGameMode() == GameMode.SPECTATOR) return;
        
        primary = TargetUtils.get(this::entityCheck, priority.get());
        if (primary == null) previousPrimary = null;
        
        if (primary == previousPrimary) return;
        
        attack(primary);
        previousPrimary = primary;
    }

    private void attack(Entity target) {
        mc.interactionManager.attackEntity(mc.player, target);
        if (swingHand.get()) mc.player.swingHand(Hand.MAIN_HAND);
    }

    @Override
    public String getInfoString() {
        return EntityUtils.getName(primary);
    }

    private boolean entityCheck(Entity entity) {
        if (entity.equals(mc.player) || entity.equals(mc.getCameraEntity())) {
            return false;
        }
        if ((ignoreWithoutCustomName.get() && !entity.hasCustomName()) || (entity instanceof LivingEntity livingEntity && livingEntity.isDead()) || !entity.isAlive()) return false;

        Box hitbox = entity.getBoundingBox();
        if (!PlayerUtils.isWithin(
                MathHelper.clamp(mc.player.getX(), hitbox.minX, hitbox.maxX),
                MathHelper.clamp(mc.player.getY(), hitbox.minY, hitbox.maxY),
                MathHelper.clamp(mc.player.getZ(), hitbox.minZ, hitbox.maxZ),
                range.get()
        )) return false;

        if (!entities.get().contains(entity.getType())) return false;
        return PlayerUtils.canSeeEntity(entity) || PlayerUtils.isWithin(entity, wallsRange.get());
    }
}
