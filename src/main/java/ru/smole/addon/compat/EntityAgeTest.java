package ru.smole.addon.compat;

import net.minecraft.world.entity.LivingEntity;

import java.util.function.Predicate;

public enum EntityAgeTest implements Predicate<LivingEntity> {
    Baby,
    Adult,
    Both;

    @Override
    public boolean test(LivingEntity entity) {
        if (this == Both) return true;
        return entity.isBaby() == (this == Baby);
    }
}
