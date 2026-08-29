package ru.smole.addon.feature.superminer.runtime;

/**
 * Where this client is aiming, as the SERVER sees it.
 *
 * <p>In {@code Client} mode that is simply the player's own rotation, because the miner
 * turns the player and {@code sendPosition} ships what it finds. In {@code Silent} nothing
 * writes the player, so this is the only place the aim exists: {@code LocalPlayerMixin}
 * reads it when the movement packet is built, and every caller that used to ask
 * {@code mc.player.getYRot()} "where am I looking" asks here instead.
 *
 * <p>The fallback is a parameter, never a read of {@code mc.player} inside this class. That
 * keeps the class free of Minecraft — it is unit-tested — and makes the Client path the
 * identity rather than a re-derivation of it.
 *
 * <p>Static because the mixin has no other way to reach the module, and {@code volatile}
 * because publish happens on the render thread ({@code HeadDriver.applyFrame}) while the
 * read happens on the client tick thread.
 */
public final class ServerAim {

    private static volatile boolean active;
    private static volatile float yaw;
    private static volatile float pitch;

    private ServerAim() {}

    public static boolean active() {
        return active;
    }

    public static float yaw(float fallback) {
        return active ? yaw : fallback;
    }

    public static float pitch(float fallback) {
        return active ? pitch : fallback;
    }

    /** Take over the outgoing rotation. A non-finite pair is refused, not shipped. */
    public static void publish(float yaw, float pitch) {
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) return;
        ServerAim.yaw = yaw;
        ServerAim.pitch = pitch;
        active = true;
    }

    /** Hand the outgoing rotation back to the player: module off, mode Client, or stood down. */
    public static void release() {
        active = false;
    }
}
