package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.client.Minecraft;
import net.minecraft.client.KeyMapping;
import net.minecraft.core.BlockPos;
import ru.smole.addon.feature.superminer.*;
import ru.smole.addon.mixin.IKeyBindingAccessor;
import ru.smole.addon.mixin.IMinecraftClientAccessor;

public final class BreakDriver {

    private final Minecraft mc = Minecraft.getInstance();
    private final MinerSettings cfg;
    private final BlockScanner scanner;
    private final SilentBreaker silentBreaker;

    public boolean attackKeyPressed = false;
    public boolean attackLatched = false;

    private int holdResetTimer = 0;
    private boolean isInResetPause = false;
    private int resetPauseTicks = 0;

    public BreakDriver(MinerSettings cfg, BlockScanner scanner) {
        this.cfg = cfg;
        this.scanner = scanner;
        this.silentBreaker = new SilentBreaker(scanner);
    }

    public void reset() {
        attackKeyPressed = false;
        attackLatched = false;
        holdResetTimer = 0;
        isInResetPause = false;
        resetPauseTicks = 0;
    }

    public void sampleLatch() {
        attackLatched = AttackLatchPolicy.mustReleaseAttack(
            ((IMinecraftClientAccessor) mc).getAttackCooldown(),
            mc.gui.screen() != null || mc.gui.overlay() != null);
    }

    public void releaseAndReset() {
        silentBreaker.abort();
        setAttackKeyPressed(false);
        attackKeyPressed = false;
        holdResetTimer = 0;
        isInResetPause = false;
        resetPauseTicks = 0;
    }

    private boolean crosshairOnWantedBlock() {
        BlockPos cb = scanner.getCrosshairBlock();
        return cb != null && scanner.wantedAt(cb);
    }

    public void hold(boolean shouldHold) {
        if (mc.player == null || mc.level == null) return;

        if (shouldHold && !crosshairOnWantedBlock()) {
            shouldHold = false;
        }

        if (shouldHold && attackLatched) {
            shouldHold = false;
        }

        if (cfg.silent()) {
            silentBreaker.drive(shouldHold);
            attackKeyPressed = shouldHold;
            return;
        }

        if (shouldHold) {
            if (cfg.holdReset.get() && cfg.mineMode.get() == MineMode.Hold) {
                holdResetTimer++;
                int resetIntervalTicks = (int) (cfg.holdResetInterval.get() * 20);

                if (isInResetPause) {
                    resetPauseTicks++;
                    if (resetPauseTicks >= 2) {
                        isInResetPause = false;
                        resetPauseTicks = 0;
                        setAttackKeyPressed(true);
                        attackKeyPressed = true;
                    }
                    return;
                }

                if (holdResetTimer >= resetIntervalTicks) {
                    holdResetTimer = 0;
                    isInResetPause = true;
                    setAttackKeyPressed(false);
                    attackKeyPressed = false;
                    return;
                }
            }

            mc.options.keyAttack.setDown(true);
            attackKeyPressed = true;
        } else {
            if (attackKeyPressed) {
                setAttackKeyPressed(false);
                attackKeyPressed = false;
            }
            holdResetTimer = 0;
            isInResetPause = false;
            resetPauseTicks = 0;
        }
    }

    public void setAttackKeyPressed(boolean pressed) {
        KeyMapping keyAttack = mc.options.keyAttack;
        if (pressed) {
            if (!keyAttack.isDown()) {
                IKeyBindingAccessor accessor = (IKeyBindingAccessor) keyAttack;
                accessor.setTimesPressed(accessor.getTimesPressed() + 1);
            }
            keyAttack.setDown(true);
        } else {
            keyAttack.setDown(false);
        }
    }
}
