package ru.smole.addon.feature;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.EntityTypeListSetting;
import meteordevelopment.meteorclient.settings.EnumSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.combat.KillAura;
import meteordevelopment.meteorclient.utils.entity.EntityUtils;
import meteordevelopment.meteorclient.utils.entity.SortPriority;
import meteordevelopment.meteorclient.utils.entity.Target;
import meteordevelopment.meteorclient.utils.entity.TargetUtils;
import meteordevelopment.meteorclient.utils.player.InvUtils;
import meteordevelopment.meteorclient.utils.player.PlayerUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.utils.world.TickRate;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.AABB;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.util.EntityLabel;
import ru.smole.addon.util.Swing;

/**
 * Kills the Badlands Worms of Fysh, which only the Worm Blade can hurt: swaps the hotbar to the
 * blade before every hit and does nothing at all when the hotbar has no blade.
 *
 * <p>The worm is a slime wearing a label — its own custom name, a text display riding it, or one
 * floating just over it; the server is free to pick, so all three are read. The blade is found
 * by its item name, the same way. Both names are settings.
 *
 * <p>The tick is the {@link RightAura} tick with the weapon predicate replaced: find the blade or
 * stand down; find worms in range or stand down; swap if not already holding the blade; hit once
 * the blade is really in hand and the delay has run. {@code swap-back} returns the previous slot
 * once no worm is left in range.
 */
public class WormAura extends Module {

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgTargeting = settings.createGroup("Targeting");
    private final SettingGroup sgTiming = settings.createGroup("Timing");

    // General

    private final Setting<String> bladeName = sgGeneral.add(new StringSetting.Builder()
            .name("blade-name")
            .description("Item name of the only weapon that hurts the worm. Matched as a substring, colours ignored.")
            .defaultValue("Worm Blade")
            .build()
    );

    private final Setting<String> wormName = sgGeneral.add(new StringSetting.Builder()
            .name("worm-name")
            .description("Name shown over the worm. Matched as a substring, colours ignored, so the level and hearts around it do not matter.")
            .defaultValue("Badlands Worm")
            .build()
    );

    private final Setting<KillAura.RotationMode> rotation = sgGeneral.add(new EnumSetting.Builder<KillAura.RotationMode>()
            .name("rotate")
            .description("Determines when you should rotate towards the target.")
            .defaultValue(KillAura.RotationMode.Always)
            .build()
    );

    private final Setting<Boolean> swapBack = sgGeneral.add(new BoolSetting.Builder()
            .name("swap-back")
            .description("Returns to the slot you held before the blade once no worm is left in range.")
            .defaultValue(true)
            .build()
    );

    // Targeting

    private final Setting<Set<EntityType<?>>> entities = sgTargeting.add(new EntityTypeListSetting.Builder()
            .name("entities")
            .description("What the worm is under its label.")
            .onlyAttackable()
            .defaultValue(EntityTypes.SLIME)
            .build()
    );

    private final Setting<SortPriority> priority = sgTargeting.add(new EnumSetting.Builder<SortPriority>()
            .name("priority")
            .description("How to filter targets within range.")
            .defaultValue(SortPriority.ClosestAngle)
            .build()
    );

    private final Setting<Integer> maxTargets = sgTargeting.add(new IntSetting.Builder()
            .name("max-targets")
            .description("How many worms to hit at once.")
            .defaultValue(1)
            .min(1)
            .sliderRange(1, 5)
            .build()
    );

    private final Setting<Double> range = sgTargeting.add(new DoubleSetting.Builder()
            .name("range")
            .description("The maximum range the worm can be to attack it.")
            .defaultValue(4.5)
            .min(0)
            .sliderMax(6)
            .build()
    );

    private final Setting<Double> wallsRange = sgTargeting.add(new DoubleSetting.Builder()
            .name("walls-range")
            .description("The maximum range the worm can be attacked through walls.")
            .defaultValue(3.5)
            .min(0)
            .sliderMax(6)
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
            .description("Does not hit while using an item.")
            .defaultValue(false)
            .build()
    );

    private final Setting<Boolean> tpsSync = sgTiming.add(new BoolSetting.Builder()
            .name("TPS-sync")
            .description("Tries to sync hit delay with the server's TPS.")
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
            .description("How fast you hit the worm in ticks.")
            .defaultValue(11)
            .min(0)
            .sliderMax(60)
            .visible(customDelay::get)
            .build()
    );

    private final Setting<Integer> switchDelay = sgTiming.add(new IntSetting.Builder()
            .name("switch-delay")
            .description("Ticks to wait after switching to the blade before hitting. One tick lets the server see the blade before the hit arrives.")
            .defaultValue(1)
            .min(0)
            .sliderMax(10)
            .build()
    );

    private final List<Entity> targets = new ArrayList<>();
    private final List<Entity> labels = new ArrayList<>();
    private final List<String> hotbarNames = new ArrayList<>(9);

    private int switchTimer, hitTimer;
    private int previousSlot = -1;
    private boolean swapped;
    private boolean noBlade;

    public WormAura() {
        super(SmoleAddon.CATEGORY, "worm-aura", "Kills Badlands Worms with the Worm Blade, switching to it before every hit. Does nothing without the blade.");
    }

    @Override
    public void onDeactivate() {
        standDown();
        targets.clear();
        labels.clear();
        noBlade = false;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        if (mc.player == null || mc.level == null) return;
        if (!mc.player.isAlive() || PlayerUtils.getGameMode() == GameType.SPECTATOR) {
            standDown();
            return;
        }
        if (pauseOnUse.get() && (mc.gameMode.isDestroying() || mc.player.isUsingItem())) {
            standDown();
            return;
        }
        if (TickRate.INSTANCE.getTimeSinceLastTick() >= 1f && pauseOnLag.get()) return;

        int blade = bladeSlot();
        noBlade = blade < 0;
        if (noBlade) {
            // The whole point: without the blade the worm cannot be hurt, so nothing is done.
            standDown();
            return;
        }

        collectLabels();
        targets.clear();
        TargetUtils.getList(targets, this::isWorm, priority.get(), maxTargets.get());

        if (targets.isEmpty()) {
            standDown();
            return;
        }

        int selected = mc.player.getInventory().getSelectedSlot();
        if (selected != blade) {
            if (!swapped) {
                previousSlot = selected;
                swapped = true;
            }
            InvUtils.swap(blade, false);
        }

        // The swap above went out this tick; the hit only follows once the blade is really in hand.
        if (!WormHunt.nameMatches(mc.player.getMainHandItem().getHoverName().getString(), bladeName.get())) return;

        Entity primary = targets.getFirst();
        if (rotation.get() == KillAura.RotationMode.Always) {
            Rotations.rotate(Rotations.getYaw(primary), Rotations.getPitch(primary, Target.Body));
        }

        if (delayCheck()) targets.forEach(this::attack);
    }

    @EventHandler
    private void onSendPacket(PacketEvent.Send event) {
        if (event.packet instanceof ServerboundSetCarriedItemPacket) switchTimer = switchDelay.get();
    }

    /** Hotbar slot holding the blade, or -1 when the hotbar has none. */
    private int bladeSlot() {
        hotbarNames.clear();
        for (int slot = 0; slot < 9; slot++) {
            hotbarNames.add(mc.player.getInventory().getItem(slot).getHoverName().getString());
        }

        return WormHunt.bladeSlot(hotbarNames, bladeName.get());
    }

    /**
     * Every floating label in reach that names a worm, gathered once per tick so each candidate
     * body only has to ask whether one of them stands on it.
     */
    private void collectLabels() {
        labels.clear();

        double reach = range.get() + WormHunt.ABOVE_TOP_LIMIT + 1;
        double reachSq = reach * reach;

        for (Entity entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof Display.TextDisplay) && !(entity instanceof ArmorStand)) continue;
            if (entity.distanceToSqr(mc.player) > reachSq) continue;
            if (!WormHunt.nameMatches(EntityLabel.text(entity), wormName.get())) continue;

            labels.add(entity);
        }
    }

    private boolean isWorm(Entity entity) {
        if (entity.equals(mc.player) || entity.equals(mc.getCameraEntity())) return false;
        if (!entities.get().contains(entity.getType())) return false;
        if ((entity instanceof LivingEntity living && living.isDeadOrDying()) || !entity.isAlive()) return false;

        AABB hitbox = entity.getBoundingBox();
        if (!PlayerUtils.isWithin(
                Mth.clamp(mc.player.getX(), hitbox.minX, hitbox.maxX),
                Mth.clamp(mc.player.getY(), hitbox.minY, hitbox.maxY),
                Mth.clamp(mc.player.getZ(), hitbox.minZ, hitbox.maxZ),
                range.get()
        )) return false;

        if (!PlayerUtils.canSeeEntity(entity) && !PlayerUtils.isWithin(entity, wallsRange.get())) return false;

        return isLabelledWorm(entity, hitbox);
    }

    /** The label is the mob's own name, a passenger's, or a free-floating one standing on top. */
    private boolean isLabelledWorm(Entity entity, AABB hitbox) {
        String needle = wormName.get();

        if (WormHunt.nameMatches(EntityLabel.text(entity), needle)) return true;

        for (Entity passenger : entity.getPassengers()) {
            if (WormHunt.nameMatches(EntityLabel.text(passenger), needle)) return true;
        }

        double centreX = (hitbox.minX + hitbox.maxX) / 2;
        double centreZ = (hitbox.minZ + hitbox.maxZ) / 2;
        double halfWidth = (hitbox.maxX - hitbox.minX) / 2;

        for (Entity label : labels) {
            if (WormHunt.hologramAbove(label.getX() - centreX, label.getZ() - centreZ, label.getY() - hitbox.maxY, halfWidth)) {
                return true;
            }
        }

        return false;
    }

    private boolean delayCheck() {
        if (switchTimer > 0) {
            switchTimer--;
            return false;
        }

        float delay = customDelay.get() ? hitDelay.get() : 0.5f;
        if (tpsSync.get()) delay /= (TickRate.INSTANCE.getTickRate() / 20);

        if (customDelay.get()) {
            if (hitTimer < delay) {
                hitTimer++;
                return false;
            }
            return true;
        }

        return mc.player.getAttackStrengthScale(delay) >= 1;
    }

    private void attack(Entity target) {
        if (rotation.get() == KillAura.RotationMode.OnHit) {
            Rotations.rotate(Rotations.getYaw(target), Rotations.getPitch(target, Target.Body));
        }

        mc.gameMode.attack(mc.player, target);
        Swing.mainHand(mc);

        hitTimer = 0;
    }

    /** No worm to hit: give the previous slot back if we took it. */
    private void standDown() {
        targets.clear();

        if (!swapped) return;
        swapped = false;

        if (swapBack.get() && mc.player != null) InvUtils.swap(previousSlot, false);
        previousSlot = -1;
    }

    @Override
    public String getInfoString() {
        if (noBlade) return "no blade";
        if (!targets.isEmpty()) return EntityUtils.getName(targets.getFirst());
        return null;
    }
}
