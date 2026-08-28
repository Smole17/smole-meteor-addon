package ru.smole.addon.feature.superminer;

/**
 * Turns "walk forward along the aim" into "walk along the aim while facing somewhere else".
 *
 * <p>With the camera free and the aim silent, three things the server holds must still
 * agree: the rotation we sent, the key presses we sent, and the positions that follow.
 * Vanilla derives movement from the CLIENT yaw, so leaving the input alone would walk the
 * camera's way while the server reconstructed the aim's way, and every step would be a
 * mismatch. Rotating the input by the difference makes the two identical — the keys stay
 * honest, and the movement is the one the server expects.
 *
 * <p>The matrix is vanilla's own, from {@code LivingEntity.getInputVector}.
 */
public final class MoveFixPolicy {

    private MoveFixPolicy() {}

    /** An input vector as vanilla holds it: x is strafe, y (here: forward) is forward. */
    public record Move(float strafe, float forward) {}

    public static Move rotate(float strafe, float forward, float deltaDeg) {
        if (strafe == 0f && forward == 0f) return new Move(strafe, forward);

        double delta = Math.toRadians(deltaDeg);
        float sin = (float) Math.sin(delta);
        float cos = (float) Math.cos(delta);

        return new Move(strafe * cos - forward * sin, forward * cos + strafe * sin);
    }
}
