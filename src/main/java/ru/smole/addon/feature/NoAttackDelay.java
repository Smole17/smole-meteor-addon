package ru.smole.addon.feature;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.mixin.ILivingEntityAccessor;
import ru.smole.addon.mixin.IMinecraftClientAccessor;

/**
 * Takes the two client-side waits off attacking.
 *
 * <p><b>The miss lockout.</b> {@code Minecraft.startAttack} returns immediately while
 * {@code missTime > 0} and stamps it at 10 every time a swing lands on nothing, so
 * holding attack at air is worth two clicks a second. The field is decremented once
 * per tick and read nowhere else — zeroing it after the tick has run gives the next
 * {@code handleKeybinds} a clean counter, and the swing rate becomes the tick rate.
 *
 * <p><b>The 1.9 charge.</b> {@code getAttackStrengthScale} is the swing ticker over the
 * item's attack-speed delay. The client never blocks an attack on it — it drives the
 * cooldown indicator, the crit and sweep effects, and the aura gates in this addon —
 * so filling it removes the wait those impose. It does not raise the damage the server
 * applies: the server counts its own ticks from the attack packets it receives.
 */
public class NoAttackDelay extends Module {

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Boolean> missDelay = sgGeneral.add(new BoolSetting.Builder()
        .name("miss-delay")
        .description("Clears the 10-tick lockout vanilla stamps after a swing that hit nothing.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> attackCharge = sgGeneral.add(new BoolSetting.Builder()
        .name("attack-charge")
        .description("Keeps the 1.9 attack charge full, so nothing waits on the cooldown bar. Client-side only: the server still scales damage by its own counter.")
        .defaultValue(true)
        .build()
    );

    public NoAttackDelay() {
        super(SmoleAddon.CATEGORY, "no-attack-delay", "Removes the client-side waits between attacks: the miss lockout and the 1.9 attack charge.");
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null) return;

        // Post, not Pre: the tick writes missTime in three places — the open-screen
        // stamp, startAttack inside handleKeybinds, and the decrement after it — and
        // all three are behind us here, so the value survives into the next tick's
        // startAttack. Leaving it alone while gui.screen() is up keeps the 10000 stamp
        // standing, which is what stops block breaking through a GUI; opening that up
        // is Meteor's Multitask, not this module.
        if (missDelay.get() && mc.gui != null && mc.gui.screen() == null && mc.gui.overlay() == null) {
            ((IMinecraftClientAccessor) mc).setAttackCooldown(0);
        }

        // Ceil of the item's delay rather than some huge number: it reads as a full
        // charge in getAttackStrengthScale and stays a value the field could hold on
        // its own.
        if (attackCharge.get()) {
            ((ILivingEntityAccessor) mc.player).setAttackStrengthTicker(
                (int) Math.ceil(mc.player.getCurrentItemAttackStrengthDelay()));
        }
    }
}
