package ru.smole.addon.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

import net.minecraft.client.MinecraftClient;

@Mixin(MinecraftClient.class)
public interface IMinecraftClientAccessor {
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
