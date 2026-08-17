package ru.smole.addon.feature;

import net.minecraft.world.entity.EntityTypes;
import java.util.ArrayList;
import java.util.List;

import com.mojang.authlib.properties.PropertyMap;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.pathing.PathManagers;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringListSetting;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.entity.EntityUtils;
import meteordevelopment.meteorclient.utils.entity.SortPriority;
import meteordevelopment.meteorclient.utils.entity.TargetUtils;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.world.TickRate;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Display.ItemDisplay;
import net.minecraft.world.entity.Display.ItemDisplay.ItemRenderState;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.PlayerHeadItem;
import net.minecraft.world.phys.AABB;
import net.minecraft.util.Mth;
import net.minecraft.world.level.GameType;
import ru.smole.addon.SmoleAddon;

public class MeleeGiftAura extends Module {

    private final SettingGroup sgTargeting = settings.createGroup("Targeting");
    private final SettingGroup sgTiming = settings.createGroup("Timing");

    // Targeting

    private final Setting<SortPriority> priority = sgTargeting.add(
            new EnumSetting.Builder<SortPriority>()
                    .name("priority")
                    .description("How to filter targets within range.")
                    .defaultValue(SortPriority.ClosestAngle)
                    .build()
    );

    private final Setting<Integer> maxTargets = sgTargeting.add(new IntSetting.Builder()
            .name("max-targets")
            .description("How many entities to target at once.")
            .defaultValue(1)
            .min(1)
            .sliderRange(1, 5)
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

    private final Setting<List<String>> textureTargets = sgTargeting.add(
            new StringListSetting.Builder()
                    .name("texture-targets")
                    .description("Check gift texture to target.")
                    .defaultValue(List.of(
                            // UNCOMMON
                            "yJ0ZXh0dXJlcyI6eyJTS0lOIjp7InVybCI6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvMjhkYzNjODQ0OTFjNGZmMTAzZGU2ZWEwMTg4MGUyZDgzNDMyY2Q0ODc4Yjg0ZDZiNDMyNTNjYzUxZmQ5NzhlNyJ9fX0=",
                            // RARE,
                            "eyJ0ZXh0dXJlcyI6eyJTS0lOIjp7InVybCI6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvYjU2NTFhMThmNTQ3MTRiMGI4ZjdmMDExYzAxODM3M2IzM2ZkMTU0MWNhNmYxY2ZlN2E2Yzk3YjY1MjQxZjUifX19",
                            // LEGENDARY
                            "eyJ0ZXh0dXJlcyI6eyJTS0lOIjp7InVybCI6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvYWJkOTg3OTJkZDkyZDk3MTk4OTQzNDFhYzkwMTJhNTg0YzQ0Mjg1NThmZDJjNzEyZjc4ZTVmMGQ0ZGE4NTQ3MCJ9fX0=",
                            // MYTHICAL
                            "eyJ0ZXh0dXJlcyI6eyJTS0lOIjp7InVybCI6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3RleHR1cmUvZGMyZjVjNWJlNmI1NzUwMTY3NzM3MzU5NzRjOWNhODgwN2UzMDI1ZTAxYjBlNjc2Y2E3MTQ3ZTAwNTQ1YjUxMCJ9fX0="
                    ))
                    .build()
    );

    // Timing

    private final Setting<Boolean> pauseOnLag = sgTiming.add(new BoolSetting.Builder()
            .name("pause-on-lag")
            .description("Pauses if the server is lagging.")
            .defaultValue(true)
            .build()
    );

    private final Setting<Boolean> pauseOnUse = sgTiming.add(new BoolSetting.Builder()
            .name("pause-on-use")
            .description("Does not click while using an item.")
            .defaultValue(false)
            .build()
    );

    private final Setting<Boolean> tpsSync = sgTiming.add(new BoolSetting.Builder()
            .name("TPS-sync")
            .description("Tries to sync click delay with the server's TPS.")
            .defaultValue(true)
            .build()
    );

    private final Setting<Boolean> customDelay = sgTiming.add(new BoolSetting.Builder()
            .name("custom-delay")
            .description("Use a custom delay instead of the vanilla cooldown.")
            .defaultValue(false)
            .build()
    );

    private final Setting<Integer> hitDelay = sgTiming.add(new IntSetting.Builder()
            .name("hit-delay")
            .description("How fast you hit the entity in ticks.")
            .defaultValue(11)
            .min(0)
            .sliderMax(60)
            .visible(customDelay::get)
            .build()
    );

    private final List<Entity> targets = new ArrayList<>();
    private int hitTimer;
    private boolean wasPathing = false;

    public MeleeGiftAura() {
        super(SmoleAddon.CATEGORY, "MeleeSim-gift-aura", "Clicks gifts on MeleeSim around you.");
    }

    @Override
    public void onDeactivate() {
        targets.clear();
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (!mc.player.isAlive() || PlayerUtils.getGameMode() == GameType.SPECTATOR) {
            return;
        }
        if (pauseOnUse.get() && (mc.gameMode.isDestroying()
                || mc.player.isUsingItem())) {
            return;
        }
        if (TickRate.INSTANCE.getTimeSinceLastTick() >= 1f && pauseOnLag.get()) {
            return;
        }

        targets.clear();
        TargetUtils.getList(targets, this::entityCheck, priority.get(), maxTargets.get());

        if (targets.isEmpty()) {
            if (wasPathing) {
                PathManagers.get().resume();
                wasPathing = false;
            }
            return;
        }

        if (delayCheck()) {
            targets.forEach(this::click);
        }
    }

    private boolean entityCheck(Entity entity) {
        if (entity.getType() != EntityTypes.ITEM_DISPLAY) {
            return false;
        }

        AABB hitbox = entity.getBoundingBox();
        if (!PlayerUtils.isWithin(
                Mth.clamp(mc.player.getX(), hitbox.minX, hitbox.maxX),
                Mth.clamp(mc.player.getY(), hitbox.minY, hitbox.maxY),
                Mth.clamp(mc.player.getZ(), hitbox.minZ, hitbox.maxZ),
                range.get()
        )) {
            return false;
        }

        if (!(entity instanceof ItemDisplay display)) {
            return false;
        }

        ItemRenderState data = display.itemRenderState();

        if (data == null) {
            return false;
        }

        ItemStack itemStack = data.itemStack();
        if (!(itemStack.getItem() instanceof PlayerHeadItem)) {
            return false;
        }

        PropertyMap properties = itemStack.get(DataComponents.PROFILE).partialProfile()
                .properties();
        String textureValue = properties.get("textures").stream().findFirst().get().value();

        return textureTargets.get().contains(textureValue);
    }

    private boolean delayCheck() {
        float delay = (customDelay.get()) ? hitDelay.get() : 0.5f;
        if (tpsSync.get()) {
            delay /= (TickRate.INSTANCE.getTickRate() / 20);
        }

        if (customDelay.get()) {
            if (hitTimer < delay) {
                hitTimer++;
                return false;
            } else {
                return true;
            }
        } else {
            return mc.player.getAttackStrengthScale(delay) >= 1;
        }
    }

    private void click(Entity target) {
        Entity interaction = foundInteraction(target);
        if (interaction == null) {
            return;
        }

        mc.gameMode.attack(mc.player, interaction);

        hitTimer = 0;
    }

    public Entity getTarget() {
        if (!targets.isEmpty()) {
            return targets.get(0);
        }
        return null;
    }

    private Entity foundInteraction(Entity entity) {
        return TargetUtils.get(target -> target.getType() == EntityTypes.INTERACTION
                        && entity.distanceToSqr(target) <= 1,
                priority.get());
    }

    @Override
    public String getInfoString() {
        if (!targets.isEmpty()) {
            return EntityUtils.getName(getTarget());
        }
        return null;
    }
}
