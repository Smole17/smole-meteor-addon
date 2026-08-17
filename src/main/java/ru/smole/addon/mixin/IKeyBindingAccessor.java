package ru.smole.addon.mixin;

import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(KeyMapping.class)
public interface IKeyBindingAccessor {

    // 26.2: yarn timesPressed -> clickCount
    @Accessor("clickCount")
    int getTimesPressed();

    // 26.2: yarn timesPressed -> clickCount
    @Accessor("clickCount")
    void setTimesPressed(int timesPressed);
}

