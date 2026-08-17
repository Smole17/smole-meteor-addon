package ru.smole.addon.mixin.hud;

import net.minecraft.client.gui.components.BossHealthOverlay;
import net.minecraft.client.gui.components.LerpingBossEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;
import java.util.UUID;

@Mixin(BossHealthOverlay.class)
public interface BossBarHudAccessor {
    
    // 26.2: BossBarHud.bossBars -> BossHealthOverlay.events
    @Accessor("events")
    Map<UUID, LerpingBossEvent> getBossBars();
    
}
