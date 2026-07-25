package ru.smole.addon.feature.superminer;

/**
 * The last guard on anything that reaches {@code player.setYaw/setPitch}.
 *
 * <p>Two distinct hazards, both of which put an impossible value on the wire:
 *
 * <ul>
 *   <li><b>Non-finite angles.</b> {@code MathHelper.clamp} is
 *       {@code min(max(v, lo), hi)}, and both {@code Math.min} and {@code Math.max}
 *       propagate {@code NaN} — so the existing pitch clamp does <em>not</em> stop a
 *       degenerate aim vector from reaching the packet. Grim's {@code BadPacketsD}
 *       (invalid pitch) is live by default and its source comment reads
 *       "// Ban.".</li>
 *   <li><b>An out-of-band absolute assignment.</b> {@link RotationSlew} bounds every
 *       driven frame, but the deactivate restore assigns an absolute angle directly.
 *       While the module owns the camera that is a no-op (the saved angle IS the
 *       applied one). The moment it does not — the player took the mouse back while
 *       we were idle — it becomes a single-packet teleport of arbitrary size.</li>
 * </ul>
 *
 * <p>Pure; no Minecraft types.
 */
public final class AimSafety {

    private AimSafety() {}

    /** Vanilla's legal pitch range. Grim flags strictly outside it, so the
     *  boundary values themselves are legal. */
    public static final float PITCH_LIMIT = 90f;

    /** How far the head may have drifted from the angle we last applied and still
     *  count as "ours". Anything beyond this means something else moved it. */
    public static final float RESTORE_MAX_DEG = 10f;

    /** True when both angles may be written to the player. */
    public static boolean isWritable(float yaw, float pitch) {
        return Float.isFinite(yaw) && Float.isFinite(pitch);
    }

    /** Clamp pitch into the legal range, substituting {@code fallback} for a
     *  non-finite input (and 0 if that is non-finite too). */
    public static float sanitizePitch(float pitch, float fallback) {
        return clamp(Float.isFinite(pitch) ? pitch : fallback);
    }

    private static float clamp(float p) {
        if (!Float.isFinite(p)) return 0f;
        if (p > PITCH_LIMIT) return PITCH_LIMIT;
        if (p < -PITCH_LIMIT) return -PITCH_LIMIT;
        return p;
    }

    /**
     * Whether the deactivate restore may fire: only while the live head is still
     * within {@code maxDeg} of the angle we last applied, i.e. nobody has moved it
     * underneath us. Beyond that the player owns the camera and writing our saved
     * angle would emit the whole difference in one packet.
     *
     * <p>Note the permitted case is by construction a sub-{@code maxDeg} write, so
     * the restore can never be the largest delta of a session.
     */
    public static boolean restorable(float liveYaw, float livePitch,
                                     float savedYaw, float savedPitch, float maxDeg) {
        if (!isWritable(liveYaw, livePitch) || !isWritable(savedYaw, savedPitch)) return false;
        return SweepAimController.angularDistance(liveYaw, livePitch, savedYaw, savedPitch) <= maxDeg;
    }
}
