package ru.smole.addon.feature.superminer;

/**
 * Guard against vanilla's attack-cooldown latch — the reason a continuous-hold
 * miner can go minutes sweeping its head across a face while breaking nothing.
 *
 * <p>Read from 1.21.11 bytecode, {@code MinecraftClient}:
 *
 * <pre>
 * tick():
 *     if (currentScreen != null) attackCooldown = 10000;      // every tick a screen is open
 *     ...
 *     if (overlay == null &amp;&amp; currentScreen == null) {          // ONLY then does input run
 *         handleInputEvents();                                 // -> handleBlockBreaking(breaking)
 *         if (attackCooldown &gt; 0) attackCooldown--;            // 1 per tick
 *     }
 *
 * handleBlockBreaking(boolean breaking):
 *     if (!breaking) attackCooldown = 0;                       // the ONLY reset
 *     if (attackCooldown &gt; 0 || player.isUsingItem()) return;  // no break progress at all
 *     ...
 *
 * breaking = currentScreen == null &amp;&amp; !attackedThisTick
 *            &amp;&amp; attackKey.isPressed() &amp;&amp; mouse.isCursorLocked();
 * </pre>
 *
 * <p>So the moment <em>any</em> screen opens (Meteor's GUI, inventory, chat, the
 * pause menu, a server shop) vanilla stamps {@code attackCooldown = 10000} and
 * stops running the input pump that would decrement it. If the attack key is
 * held again on the first tick after that screen closes — which a bot driving
 * the key does, and a human never does, because a human's finger is off the
 * mouse while the GUI is up — then {@code breaking} is true, the reset is
 * skipped, and block breaking is dead for the 10000 ticks (500 s) the counter
 * takes to walk down at 1/tick. The head keeps sweeping (rotation is driven
 * elsewhere), the key stays held, and nothing breaks and nothing swings: a
 * player gliding his crosshair over a wall doing nothing, which is exactly the
 * shape an observer flags as a bot.
 *
 * <p>Sweep is the mode this bites because Sweep is the mode that deliberately
 * <em>never</em> releases the key between blocks (a continuous hold is what buys
 * the ~20 BPS and avoids the per-press click tell). The other break modes let
 * the key up regularly — between blocks, off a whitelisted block, on a WAIT —
 * and each of those released ticks silently clears the latch.
 *
 * <p>The fix is the release, not a write to {@code attackCooldown}: one tick with
 * the key up is exactly what the human whose behaviour we are imitating produces,
 * and it costs one tick of break progress. Zeroing the public field instead would
 * let us mine on a tick vanilla says we cannot — a state the client provably
 * cannot reach, i.e. the same class of tell {@code pause-on-screen} exists to
 * avoid.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes.
 */
public final class AttackLatchPolicy {

    private AttackLatchPolicy() {}

    /**
     * @param attackCooldown vanilla {@code MinecraftClient.attackCooldown} right now
     * @param screenOpen     {@code currentScreen != null || getOverlay() != null} — the
     *                       window in which vanilla neither breaks blocks nor decrements
     * @return {@code true} when the attack key must be held UP this tick
     */
    public static boolean mustReleaseAttack(int attackCooldown, boolean screenOpen) {
        return screenOpen || attackCooldown > 0;
    }
}
