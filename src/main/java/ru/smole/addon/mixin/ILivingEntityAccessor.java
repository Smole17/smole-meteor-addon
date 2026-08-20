package ru.smole.addon.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(LivingEntity.class)
public interface ILivingEntityAccessor {

    /**
     * Vanilla's jump cooldown. {@code aiStep} takes off only while this reads zero
     * and stamps it back to 10 in the same breath:
     *
     * <pre>
     * if (noJumpDelay &gt; 0) --noJumpDelay;                  // 1 per tick, nothing else clears it
     * ...
     * if (onGround() &amp;&amp; noJumpDelay == 0) {
     *     jumpFromGround();
     *     noJumpDelay = 10;
     * }
     * </pre>
     *
     * <p>A full-height jump is airborne long enough to pay that off, so the delay
     * is invisible until the hop is short — a low ceiling, a slab, a landing on the
     * way down — and then it eats every tick the player is back on the ground early.
     * See {@code ru.smole.addon.feature.NoJumpDelay}.
     */
    @Accessor("noJumpDelay")
    void setNoJumpDelay(int ticks);

    /**
     * Ticks since the last swing. {@code Player.getAttackStrengthScale} is just this
     * over {@code getCurrentItemAttackStrengthDelay()}, so writing it up to the delay
     * is what makes the 1.9 charge read as complete: the cooldown indicator goes away
     * and every aura gating on {@code getAttackStrengthScale(delay) >= 1} stops waiting
     * (this addon's own {@code RightAura} and {@code MeleeGiftAura} both do).
     *
     * <p>Client-side only. The server keeps its own counter, reset by each attack packet
     * it receives, and scales the damage it applies by that one. See
     * {@code ru.smole.addon.feature.NoAttackDelay}.
     */
    @Accessor("attackStrengthTicker")
    void setAttackStrengthTicker(int ticks);
}
