package ru.smole.addon.feature.superminer;

/**
 * The unit view vector for an angle pair.
 *
 * <p>Exists so a caller can ask "where is the head pointing" about an angle it names, rather
 * than about {@code mc.player}. In Silent mode the player is never rotated, so
 * {@code Entity.getViewVector} answers for the human's camera and every gate built on it
 * measures the wrong head. Callers pass {@link ru.smole.addon.feature.superminer.runtime.ServerAim}'s
 * published angle instead, which is the angle the server was actually given.
 *
 * <p>The formula is {@code Entity.calculateViewVector}'s: Minecraft's yaw grows clockwise
 * from due +Z and its pitch grows downward, hence the sign on x and y.
 *
 * <p>Pure; no Minecraft types, so it is unit-tested.
 */
public final class AimFrame {

    private AimFrame() {}

    public record View(double x, double y, double z) {}

    public static View viewVector(float yawDeg, float pitchDeg) {
        double yaw = Math.toRadians(yawDeg);
        double pitch = Math.toRadians(pitchDeg);
        double cosPitch = Math.cos(pitch);
        return new View(
            -Math.sin(yaw) * cosPitch,
            -Math.sin(pitch),
            Math.cos(yaw) * cosPitch);
    }
}
