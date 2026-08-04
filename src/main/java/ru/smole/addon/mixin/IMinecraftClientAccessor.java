package ru.smole.addon.mixin;

import net.minecraft.client.MinecraftClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(MinecraftClient.class)
public interface IMinecraftClientAccessor {

    /**
     * Vanilla's attack cooldown. While it is above zero
     * {@code handleBlockBreaking} returns before touching the interaction
     * manager, so NO block breaking happens whatever the attack key says — and
     * the only thing that zeroes it is a tick handled with the key released.
     * A screen being open stamps it at 10000. See
     * {@code ru.smole.addon.feature.superminer.AttackLatchPolicy}.
     */
    @Accessor("attackCooldown")
    int getAttackCooldown();
    /**
     * Invokes the doAttack method (handles left click / attack action)
     * Yarn mapping: doAttack
     */
    @Invoker("doAttack")
    boolean invokeDoAttack();

    /**
     * Invokes the doItemUse method (handles right click / use item action)
     * Yarn mapping: doItemUse
     */
    @Invoker("doItemUse")
    void invokeDoItemUse();
}
