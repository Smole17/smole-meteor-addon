package ru.smole.addon.mixin;

import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * The three private fields that say what vanilla is doing with the break the miner is
 * holding: how far along it is, which block it belongs to, and whether vanilla is
 * refusing to advance any break at all this tick.
 *
 * <p>None of them is reachable otherwise, and without them SuperMiner cannot see the
 * two mechanics that decide throughput on a mine the tool does NOT one-shot. Both were
 * read out of 26.2 {@code MultiPlayerGameMode} bytecode, not guessed:
 *
 * <pre>
 * continueDestroyBlock(pos, dir):          // called once a tick while the key is down
 *     ensureHasSentCarriedItem();
 *     if (destroyDelay &gt; 0) { --destroyDelay; return true; }   // (1)
 *     ...
 *     if (sameDestroyTarget(pos)) {
 *         destroyProgress += ...;
 *         if (destroyProgress &gt;= 1.0F) { destroyBlock(pos); destroyProgress = 0; destroyDelay = 5; }
 *     } else return startDestroyBlock(pos, dir);               // resets destroyProgress
 *
 * stopDestroyBlock():                                          // (2)
 *     if (isDestroying) { send(ABORT_DESTROY_BLOCK, destroyBlockPos); destroyProgress = 0; ... }
 * </pre>
 *
 * <ol>
 *   <li><b>Five dead ticks after every break.</b> Nothing can break during them, wherever
 *       the crosshair is, and they only tick down while the key is held on a block
 *       ({@code Minecraft.continueAttack} calls the method only then). On the one-shot mine
 *       the sweep was tuned on they never happen — an instant block goes through
 *       {@code startDestroyBlock}, which does not set the field — which is why the ~20 BPS
 *       lawnmower never paid them and why no counter in the module ever looked. See
 *       {@link ru.smole.addon.feature.superminer.BreakDelayPolicy}.</li>
 *   <li><b>One released tick throws the whole break away.</b> With the attack key up,
 *       {@code Minecraft.continueAttack(false)} calls {@code stopDestroyBlock}, which zeroes
 *       the progress on {@code destroyBlockPos} and tells the server to abort — not on the
 *       block under the crosshair, on the one being broken. Where a block falls in one tick
 *       that costs exactly one tick; where it takes twenty-four it costs everything paid so
 *       far.</li>
 * </ol>
 *
 * <p><b>Names must be the official 26.2 ones.</b> 26.x ships unobfuscated and this addon
 * builds without a refmap, so Mixin matches an {@code @Accessor} string literally against
 * the target and javac validates none of it — a stale name compiles, ships, and throws
 * {@code InvalidMixinException} the first time the class loads, which for this one is world
 * join. {@code MixinTargetNamesTest} reflects on the real class and fails the build instead.
 */
@Mixin(MultiPlayerGameMode.class)
public interface IMultiPlayerGameModeAccessor {

    /** Ticks vanilla will refuse to advance ANY break, counting down from 5 at each break. */
    @Accessor("destroyDelay")
    int getDestroyDelay();

    /** Accumulated progress on {@link #getDestroyBlockPos()}, in [0, 1). */
    @Accessor("destroyProgress")
    float getDestroyProgress();

    /** The block that progress belongs to — NOT necessarily the one under the crosshair. */
    @Accessor("destroyBlockPos")
    BlockPos getDestroyBlockPos();
}
