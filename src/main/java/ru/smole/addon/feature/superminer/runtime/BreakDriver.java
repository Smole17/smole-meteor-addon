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


    public BreakDriver(MinerSettings cfg, BlockScanner scanner) {
        this.cfg = cfg;
        this.scanner = scanner;
        this.silentBreaker = new SilentBreaker(scanner);
    }

    public void reset() {
        attackKeyPressed = false;
        attackLatched = false;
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
            driveSilent(shouldHold);
            return;
        }

        if (shouldHold) {
            mc.options.keyAttack.setDown(true);
            attackKeyPressed = true;
        } else if (attackKeyPressed) {
            setAttackKeyPressed(false);
            attackKeyPressed = false;
        }
    }

    /**
     * The Silent actuation, shared by the Hold-mode gate above and the Sweep-mode gate
     * in {@code MinerStateMachine#driveBreakGate} — same decision either gate makes,
     * driven through the game mode rather than through vanilla's attack key.
     *
     * <p>Rotation Mode is a live setting: it can flip to Silent mid-grind, with no
     * state-machine transition and no module toggle, while the real attack key is still
     * down from the Client path. A stranded key is not harmless here — Minecraft's own
     * tick loop keeps calling continueAttack(keyAttack.isDown()) regardless of this
     * addon, driving continueDestroyBlock against mc.hitResult, which follows the
     * human's camera. Left alone that races SilentBreaker's own destroy stream against
     * the same MultiPlayerGameMode state and reintroduces exactly the exposure Silent
     * mode exists to remove. isDown() first so the ordinary case — the key was never
     * pressed — costs a read, not a write.
     */
    public void driveSilent(boolean shouldBreak) {
        if (mc.options.keyAttack.isDown()) setAttackKeyPressed(false);
        silentBreaker.drive(shouldBreak);
        attackKeyPressed = shouldBreak;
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
