package ru.smole.addon.feature.superminer;

public final class RotationSlew {

    public record Aim(float yaw, float pitch) {}

    private static final float ACCEL_RAMP_SECONDS = 0.06f;

    public static final float MAX_FRAME_SEC = 0.1f;

    public static final float STALL_FRAME_SEC = 0.25f;

    public static final float MAX_RAW_STEP_DEG = 250f;

    private static final int MAX_SUBSTEPS = 16;

    private boolean primed;
    private float cmdYaw, cmdPitch;
    private float velYaw, velPitch;

    public static float maxAccel(float maxSpeed) {
        return maxSpeed / ACCEL_RAMP_SECONDS;
    }

    public void reset() {
        primed = false;
        velYaw = 0f;
        velPitch = 0f;
    }

    public float speed() {
        return (float) Math.hypot(velYaw, velPitch);
    }

    public Aim advance(float curYaw, float curPitch,
                       float wantYaw, float wantPitch,
                       float dtSec, float tauSec, float maxSpeed) {
        if (tauSec <= 0f) {
            cmdYaw = wantYaw;
            cmdPitch = wantPitch;
            velYaw = 0f;
            velPitch = 0f;
            primed = true;
            return new Aim(wantYaw, wantPitch);
        }
        if (!primed || dtSec <= 0f) {
            cmdYaw = wantYaw;
            cmdPitch = wantPitch;
            if (!primed) {
                velYaw = 0f;
                velPitch = 0f;
                primed = true;
            }
            return new Aim(curYaw, curPitch);
        }

        float stallAt = Math.min(STALL_FRAME_SEC,
            maxSpeed > 0f ? MAX_RAW_STEP_DEG / maxSpeed : STALL_FRAME_SEC);
        if (dtSec > stallAt) {
            velYaw = 0f;
            velPitch = 0f;
            dtSec = Math.min(MAX_FRAME_SEC, stallAt);
        }

        int steps = Math.min(MAX_SUBSTEPS, Math.max(1, (int) Math.ceil(dtSec / tauSec)));
        float h = dtSec / steps;
        float w = 1f / Math.max(tauSec, h);
        float aCeil = maxAccel(maxSpeed);

        float ffYaw = SweepAimController.wrapDegrees(wantYaw - cmdYaw) / dtSec;
        float ffPitch = (wantPitch - cmdPitch) / dtSec;

        float eYaw = SweepAimController.wrapDegrees(cmdYaw - curYaw);
        float ePitch = cmdPitch - curPitch;
        cmdYaw = wantYaw;
        cmdPitch = wantPitch;

        float ffMag = (float) Math.hypot(ffYaw, ffPitch);
        if (maxSpeed > 0f && ffMag > maxSpeed) {
            float k = maxSpeed / ffMag;
            ffYaw *= k;
            ffPitch *= k;
        }

        float outYaw = curYaw;
        float outPitch = curPitch;
        for (int i = 0; i < steps; i++) {
            float aYaw = w * w * eYaw + 2f * w * (ffYaw - velYaw);
            float aPitch = w * w * ePitch + 2f * w * (ffPitch - velPitch);
            float aMag = (float) Math.hypot(aYaw, aPitch);
            if (aMag > aCeil) {
                float k = aCeil / aMag;
                aYaw *= k;
                aPitch *= k;
            }

            velYaw += aYaw * h;
            velPitch += aPitch * h;
            float vMag = (float) Math.hypot(velYaw, velPitch);
            if (maxSpeed > 0f && vMag > maxSpeed) {
                float k = maxSpeed / vMag;
                velYaw *= k;
                velPitch *= k;
            }

            float dYaw = velYaw * h;
            float dPitch = velPitch * h;
            outYaw += dYaw;
            outPitch += dPitch;
            eYaw += ffYaw * h - dYaw;
            ePitch += ffPitch * h - dPitch;
        }

        return new Aim(outYaw, outPitch);
    }
}
