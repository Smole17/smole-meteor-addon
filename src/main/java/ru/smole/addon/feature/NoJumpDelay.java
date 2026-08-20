package ru.smole.addon.feature;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.mixin.ILivingEntityAccessor;

/**
 * Clears {@code LivingEntity.noJumpDelay} every tick.
 *
 * <p>Vanilla stamps it at 10 the moment a jump leaves the ground and only counts it
 * back down one per tick, so a jump costs ten ticks whatever the key says. A full-height
 * hop is airborne for about that long, which is why the delay is invisible most of the
 * time — it only bites when the player is back on the ground early: a ceiling low enough
 * to bonk, a slab or stair step, a landing part-way down a shaft. Zeroed, holding jump
 * takes off again on the first tick of ground contact.
 *
 * <p>Local only — no packet carries the field, the server derives jumps from the
 * positions that follow.
 */
public class NoJumpDelay extends Module {

    public NoJumpDelay() {
        super(SmoleAddon.CATEGORY, "no-jump-delay", "Clears vanilla's 10-tick jump cooldown, so holding jump takes off again the tick you touch the ground.");
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null) return;

        // After aiStep has already stamped its 10 for this tick, so the next aiStep
        // reads zero and jumps.
        ((ILivingEntityAccessor) mc.player).setNoJumpDelay(0);
    }
}
