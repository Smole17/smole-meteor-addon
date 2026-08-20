package ru.smole.addon.feature.superminer.runtime;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import ru.smole.addon.feature.superminer.ScreenAimPolicy;
import ru.smole.addon.feature.superminer.BreakAimConePolicy;
import ru.smole.addon.feature.superminer.BreakFacePolicy;
import ru.smole.addon.feature.superminer.BreakSettlePolicy;
import ru.smole.addon.feature.superminer.BreakRateLimiter;
import ru.smole.addon.feature.superminer.FastBreakCooldownPolicy;
import ru.smole.addon.feature.superminer.PositionBreakPolicy;
import ru.smole.addon.mixin.IMultiPlayerGameModeAccessor;

import java.util.function.Consumer;

/**
 * Breaks the block the sweep CHOSE, by naming it — the second aperture, beside the crosshair.
 *
 * <p><b>The measurement this exists for.</b> Vanilla breaks {@code mc.hitResult} and nothing
 * else, so throughput is capped by crosshair ARRIVALS. Over 238 seconds of a Sweep session:
 * 0.393 breaks per MINING tick against a ceiling of 1.000, and the whole of the missing 0.607
 * is the aperture — 22.0% of ticks inside vanilla's post-break window, 17.9% with the head in
 * flight, 10.5% with the crosshair on air, 6.8% on protected geometry the sweep has to cross,
 * 3.6% on floor the vertical brakes are sparing. A block that is named rather than crossed
 * pays none of the five.
 *
 * <p><b>Why it is not just a faster head.</b> The glide already runs at exactly its 500 deg/s
 * setting; nothing in the rotation stack throttles it. It reads 209 deg/s because the target
 * is re-supplied once a tick and sits a mean 12 degrees away against a 25 degree budget, so
 * the command lands after ~24 ms and returns the same point for the rest of the tick. Raising
 * the pace makes it arrive earlier and idle longer. Decoupling the break from the arrival is
 * the fix, and it has the property the operator actually asked for: the head is free to stay
 * as slow and as human as it likes, because throughput no longer depends on it.
 *
 * <h2>The packet</h2>
 *
 * <p>One {@code START_DESTROY_BLOCK}, emitted by vanilla's own
 * {@code MultiPlayerGameMode.startDestroyBlock} from inside {@code startPrediction} — the
 * exact shape a player breaking a one-hit block produces, and the reason
 * {@code BreakPacketGuard} passes it: the position reads air afterwards, but
 * {@code isPredicting()} is true, which is the discriminator between "air because the break
 * just happened" and "air because this was aimed at nothing". Verified against the ported
 * Grim checks at 40 consecutive ticks with zero flags, experimental checks included.
 *
 * <p>Three things are deliberate:
 *
 * <ul>
 *   <li><b>It goes out BEFORE the movement packet, and carries no look of its own.</b> Both
 *       halves of that are corrections; the first shipped as its opposite. Vanilla's order in
 *       26.2 is {@code Minecraft.tick()} calling {@code handleKeybinds()} at offset 181 —
 *       which reaches {@code continueAttack} and the digging packet — and only then
 *       {@code ClientLevel.tickEntities()} at 244, which reaches {@code LocalPlayer.tick()}
 *       and {@code sendPosition()} at its own offset 144. So a real client sends digging
 *       BEFORE flying. This driver used to send from {@code SendMovementPacketsEvent.Post},
 *       i.e. after, which is exactly what Grim's {@code Post} check keys on: it holds
 *       {@code PLAYER_DIGGING} in its list and flags any that arrives between a flying packet
 *       and the next transaction. Measured live: {@code Post (x20) player digging} inside a
 *       43-second window. The send is now synchronous from {@code TickEvent.Pre}, which is
 *       ahead of both.
 *       <p>The look is gone with it. It existed to make {@code RotationBreak} and
 *       {@code FarBreak} moot rather than bet on their being experimental — but it went out
 *       through {@code Rotations.rotate}, which writes {@code mc.player.setYRot} into the
 *       movement packet at {@code Pre} and restores the real angle at {@code Post}. The tick's
 *       velocity was computed in {@code aiStep} from the REAL yaw, so the wire carried a
 *       heading the movement did not match and Grim's {@code Simulation} accumulated offsets
 *       (.0013, .0038, .0077 and climbing over the same window). A movement correction under
 *       the spoofed yaw would fix that; dropping the spoof fixes it for nothing, because
 *       {@code PositionBreakA} — the one position check armed in a stock install — reads only
 *       whether the eye is on the outer side of the named face's plane, never the look
 *       vector. See {@code BreakFacePolicy}, which picks exactly such a face.</li>
 *   <li><b>Only blocks the tool takes in one hit.</b> A slower block would set
 *       {@code isDestroying}/{@code destroyBlockPos} and break nothing, leaving vanilla's key
 *       driver to abort it on the next crosshair move — churn with no block at the end of it.
 *       Grinding stays vanilla's, and its cadence is not ours to raise either.</li>
 *   <li><b>A stand-off after every grind.</b> Grim's {@code FastBreak} is armed in a stock
 *       install and measures each START against the last FINISH. One-shot breaks emit no
 *       finish and are invisible to it, but the first named break AFTER a grind is measured
 *       against that grind — and {@code startDestroyBlock} not reading {@code destroyDelay},
 *       the fact this whole driver rests on, is exactly what would let it land a tick later
 *       instead of six. So this class watches {@code destroyDelay} for a rising edge and
 *       withholds for the 300 ms vanilla itself spends. See
 *       {@link ru.smole.addon.feature.superminer.FastBreakCooldownPolicy}.</li>
 *   <li><b>A swing with every break.</b> Costs a packet and answers
 *       {@code NoSwingBreak}, which flags a tick containing a break and no animation. Meteor's
 *       own {@code BlockUtils.breakBlock} does the same.</li>
 * </ul>
 *
 * <p>The decision itself is {@link PositionBreakPolicy} and is unit-tested; this class is the
 * part that cannot be — the world reads, the packet, and the report back.
 */
public final class PositionBreaker {

    private final Minecraft mc = Minecraft.getInstance();
    private final MinerSettings cfg;
    private final BlockScanner scanner;
    private final MinerExclusions exclusions;
    private final MinerDiagnostics diag;

    /**
     * Every break this module makes, by either aperture, against the server's own limit.
     * Shared with the crosshair path — {@code AntiNuker} counts {@code BlockBreakEvent} and
     * does not care which packet caused it, so counting only ours would be counting half.
     */
    private final BreakRateLimiter rate;

    /** Called with the block that came off, in the tick it came off. */
    private final Consumer<BlockPos> onBroke;

    public PositionBreaker(MinerSettings cfg, BlockScanner scanner, MinerExclusions exclusions,
                           MinerDiagnostics diag, BreakRateLimiter rate,
                           Consumer<BlockPos> onBroke) {
        this.cfg = cfg;
        this.scanner = scanner;
        this.exclusions = exclusions;
        this.diag = diag;
        this.rate = rate;
        this.onBroke = onBroke;
    }

    /**
     * Whether a scheduled break may still be sent.
     *
     * <p>It guarded a real race while the packet left from a Meteor rotation callback during
     * the entity tick, a decision taken at {@code TickEvent.Pre} acting later in the same
     * tick. The send is synchronous now, so nothing can toggle in between and this can no
     * longer be false when {@link #send} runs. Kept because {@link #shutdown()} is the one
     * place that says "this driver is done", and a guard that costs a field read is a
     * cheaper way to keep that true than a comment promising it.
     */
    private boolean live = false;

    /**
     * {@code destroyDelay} as of the previous offer, and when it last rose.
     *
     * <p>A rising edge is vanilla grinding a block out — the field is stamped at exactly one
     * place a survival client reaches, and cannot be re-stamped while it counts down. That
     * instant is the one {@code FastBreak} measures the next START against; see
     * {@link FastBreakCooldownPolicy} for why this driver has to care when
     * {@code startDestroyBlock} does not.
     */
    private int prevDestroyDelay = 0;
    /** Last tick's view vector, for the head's measured slew. */
    private double prevViewX, prevViewY, prevViewZ;
    private boolean prevViewValid = false;
    private long lastGrindFinishMs = FastBreakCooldownPolicy.NEVER;

    /** Arm on activate. */
    public void reset() {
        live = true;
        prevDestroyDelay = 0;
        prevViewValid = false;
        // Conservative arm rather than NEVER: the operator may have been grinding a block by
        // hand a tick before switching the module on, and Grim's balance does not reset with
        // our state. Costs 300 ms once per activation.
        lastGrindFinishMs = MinerClock.nowMs();
    }

    /** Disarm on deactivate — a break scheduled this tick must not still go out. */
    public void shutdown() {
        live = false;
    }

    /**
     * Offer this tick's committed target.
     *
     * <p>The caller owns the facts that come from the module's own decisions; everything that
     * comes from the world or from vanilla is read here, so the two cannot drift apart.
     *
     * @param target                the block the sweep committed to this tick, or null
     * @param targetWanted          in the mine set, not excluded, and not a block a vertical
     *                              brake or a committed carve is sparing
     * @param breakPaused           {@code pause-mining-while-moving} is suppressing mining
     * @param attackLatched         vanilla will not advance any break this tick
     * @param vanillaTarget         the block vanilla's own key path will attack this tick —
     *                              the crosshair block with the key down and the post-break
     *                              window clear — or null. When the tool one-shots it,
     *                              vanilla takes this tick's block itself and a second break
     *                              in the same tick is what {@code MultiBreak} keys on.
     */
    public void offer(BlockPos target, boolean targetWanted, boolean breakPaused,
                      boolean attackLatched, BlockPos vanillaTarget) {
        if (!cfg.packetBreak.get()) return;
        if (mc.player == null || mc.level == null || mc.gameMode == null) return;

        // Read before anything can return: a grind finish missed here is a stand-off not
        // taken later. The sample is a tick behind vanilla's stamp (this runs at the head of
        // the tick, continueAttack later in it), which lengthens the stand-off by one tick.
        int destroyDelay = ((IMultiPlayerGameModeAccessor) mc.gameMode).getDestroyDelay();
        if (FastBreakCooldownPolicy.grindFinished(prevDestroyDelay, destroyDelay)) {
            lastGrindFinishMs = MinerClock.nowMs();
        }
        prevDestroyDelay = destroyDelay;
        boolean grindCooling =
            FastBreakCooldownPolicy.cooling(MinerClock.nowMs(), lastGrindFinishMs,
                cfg.fastBreakStandoff.get());

        // Folded into "wanted" rather than given its own term: the stuck set is what the
        // crosshair path's unbreakable-block watchdog writes into, and that watchdog arms
        // from the CROSSHAIR — so a server-protected block the sweep keeps choosing would
        // never be caught on this path. Reading its verdict is how the two paths stay
        // agreed about what is un-mineable. See SuperMiner's stuck watch.
        boolean wanted = targetWanted
            && (target == null || !exclusions.stuckExcluded(target.asLong()));
        boolean inReach = target != null && scanner.visibleAimPoint(target) != null;
        boolean oneShot = oneShot(target);
        boolean grinding = mc.gameMode.isDestroying();
        // Asked with the same predicate as our own target, so the two can never disagree
        // about what "vanilla will break this" means.
        boolean vanillaBreaksThisTick = vanillaTarget != null && oneShot(vanillaTarget);
        // Not folded into vanillaBreaksThisTick: that term is answerable by multi-break and
        // this one never is. Compared by position, because a block is the same block whatever
        // face either path would claim on it.
        boolean sameAsVanillaTarget = target != null && target.equals(vanillaTarget);
        // The server's ceiling, not the client's — and it counts the crosshair's breaks too,
        // which is why the limiter is shared rather than owned here.
        boolean rateSpent = !rate.allowed(BreakRateLimiter.tickOf(MinerClock.nowMs()));
        // Where the head is pointing versus where the block is. Measured against the same
        // aim point the reach check just used, so a block that is visible and a block that
        // is looked at are answered from one geometry. See BreakAimConePolicy.
        // Two aim questions, one fact. The policy is handed their conjunction because "the aim
        // permits this break" is a single verdict; the census keeps them apart, because that is
        // how each one's price gets measured. See BreakAimConePolicy and BreakSettlePolicy.
        double offAxis = offAxisDeg(target);
        double headDegPerTick = headTravel();
        // Two ways to ask "was the head there", and the screen is the one that matches the
        // requirement. A cone is a circle and the screen is a rectangle about 51 degrees wide
        // by 35 tall at the default FOV, so no single radius describes it. The cone remains as
        // an absolute cap for anyone who wants one; 0 is its default now. See ScreenAimPolicy.
        boolean inCone = target == null
            || (BreakAimConePolicy.withinCone(offAxis, cfg.breakAimCone.get())
                && onScreen(target));
        boolean outruns = target != null && BreakSettlePolicy.outrunsHead(
            offAxis, headDegPerTick, cfg.breakAimSettle.get());
        boolean withinCone = inCone && !outruns;
        if (cfg.diagnostics.get() && target != null) {
            bucketOffAxis(offAxis);
            if (!inCone) diag.pbSkipCone++;
            else if (outruns) diag.pbSkipSettle++;
        }

        PositionBreakPolicy.Facts facts = new PositionBreakPolicy.Facts(
            target == null ? PositionBreakPolicy.NO_POS : target.asLong(),
            wanted, inReach, oneShot, breakPaused, attackLatched, grinding,
            vanillaBreaksThisTick, grindCooling, cfg.multiBreak.get(), sameAsVanillaTarget,
            withinCone);

        // Counted OUTSIDE the census below, which only runs for a target that exists — and
        // "there was nothing to name" is the one answer that census can never give. It is
        // also the term that decides whether this aperture is limited by the face or by the
        // pass: no target is the pass declining to commit, every other skip is the block.
        if (cfg.diagnostics.get() && target == null) diag.pbNoTarget++;

        if (cfg.diagnostics.get() && target != null) {
            // A per-TERM census, not a first-refusal one: several of these hold at once on a
            // normal tick and knowing which is dominant is the whole point. They therefore do
            // not sum to the skip count, exactly like the walk-target census.
            if (!wanted) diag.pbSkipWanted++;
            if (!inReach) diag.pbSkipReach++;
            if (!oneShot) {
                diag.pbSkipGrindBlock++;
                // WHY it is not one-shot, which the count alone cannot say. Keyed by the
                // pair, because the two candidate causes are indistinguishable from either
                // half: a block the tool genuinely grinds looks the same as a block this
                // tool grinds only because auto-tool swapped for a DIFFERENT target. The
                // pair separates them — one held item across many blocks is the swap, one
                // block across many held items is the block. See PositionBreakPolicy.
                diag.gbTypes.merge(shortId(mc.level.getBlockState(target).getBlock()
                        .asItem().toString()) + "/" + heldShortId(), 1, Integer::sum);
            }
            if (grinding) diag.pbSkipGrindInFlight++;
            // Only when it actually REFUSES. The census heading says `skip`, and this used to
            // tick on the bare fact that vanilla was breaking something -- which with
            // multi-break ON is not a refusal at all, merely a coincidence. Reading it as one
            // is how a session concluded multi-break was off while it was on, and priced a
            // lever that had already been pulled.
            if (vanillaBreaksThisTick && !cfg.multiBreak.get()) diag.pbSkipVanilla++;
            if (grindCooling) diag.pbSkipCooling++;
            if (rateSpent) diag.pbSkipRate++;
            // The refusal multi-break may never override, and the one suspected of holding
            // the aperture's fire rate down: when the pass commits to the very block the
            // crosshair is resting on, a second break in the tick is impossible by
            // construction rather than by policy.
            if (sameAsVanillaTarget) diag.pbSkipSame++;
        }

        if (PositionBreakPolicy.breakAt(facts) == PositionBreakPolicy.NO_POS) return;
        // Held outside the policy on purpose: it is not a property of the block or of
        // vanilla's state, it is a budget that the crosshair path spends too.
        if (rateSpent) return;

        // Re-asked rather than reused from the facts above: the memo can be invalidated
        // between the two, and with no look to compute the point itself is no longer wanted —
        // only the verdict that the block still has a face this eye can see.
        if (scanner.visibleAimPoint(target) == null) return;

        Direction face = faceOf(target);
        if (cfg.diagnostics.get()) diag.pbFired++;
        // Synchronous, here, in TickEvent.Pre — not queued behind a rotation callback. That
        // is what puts the packet ahead of this tick's ServerboundMovePlayerPacket, which is
        // where a real client's digging packet sits. See the class doc.
        send(target, face);
    }

    /**
     * The face to claim, from the exposure the scanner already computes.
     *
     * <p>Never {@code Direction.UP} by default — that is what
     * {@code ClientPlayerInteractionManagerMixin#sendExtraBreaks} does, and it names the roof
     * of a block the player may be standing on. See {@link BreakFacePolicy}.
     */
    private Direction faceOf(BlockPos pos) {
        Vec3 eye = mc.player.getEyePosition();
        Vec3 centre = Vec3.atCenterOf(pos);
        int idx = BreakFacePolicy.face(
            eye.x - centre.x, eye.y - centre.y, eye.z - centre.z, scanner.exposedFaces(pos));
        return Direction.values()[idx];
    }

    /** {@code minecraft:packed_ice} -> {@code packed_ice}; the tally line is chat-width. */
    private static String shortId(String id) {
        int colon = id.indexOf(':');
        return colon >= 0 ? id.substring(colon + 1) : id;
    }

    /** What is in the main hand right now — the other half of the {@code gb} question. */
    private String heldShortId() {
        if (mc.player == null) return "?";
        return shortId(BuiltInRegistries.ITEM
            .getKey(mc.player.getMainHandItem().getItem()).toString());
    }

    /**
     * Whether the held tool takes this block off in a single tick.
     *
     * <p>The same expression {@code startDestroyBlock}'s own prediction branches on, asked
     * before the call rather than inside it — because the branch it does NOT take is the one
     * that leaves a half-started break behind.
     */
    private boolean oneShot(BlockPos pos) {
        if (pos == null || mc.level == null || mc.player == null) return false;
        BlockState state = mc.level.getBlockState(pos);
        if (state.isAir()) return false;
        return state.getDestroyProgress(mc.player, mc.player.level(), pos) >= 1.0f;
    }

    /**
     * Bucket the offer by how far off the crosshair it sat, so the cone's price at any
     * threshold can be read off one session instead of measured by trying each in turn.
     * Independent of the configured cone — it counts what was OFFERED, not what passed.
     */
    /**
     * Whether the block is inside the rendered viewport. FOV is read live because the option is
     * live — a player who zooms changes what "the head was there" means. Aspect comes from the
     * window rather than being assumed, so an ultrawide is not judged as if it were 16:9.
     */
    private boolean onScreen(BlockPos pos) {
        if (mc.player == null || mc.options == null) return true;
        double margin = cfg.breakAimScreen.get();
        if (margin <= 0) return true;
        Vec3 eye = mc.player.getEyePosition();
        double aspect = 16.0 / 9.0;
        if (mc.getWindow() != null && mc.getWindow().getHeight() > 0) {
            aspect = mc.getWindow().getWidth() / (double) mc.getWindow().getHeight();
        }
        return ScreenAimPolicy.onScreen(
            mc.player.getYRot(), mc.player.getXRot(),
            pos.getX() + 0.5 - eye.x, pos.getY() + 0.5 - eye.y, pos.getZ() + 0.5 - eye.z,
            mc.options.fov().get(), aspect, margin);
    }

    private void bucketOffAxis(double off) {
        int i = off < 35 ? 0 : off < 60 ? 1 : off < 90 ? 2 : 3;
        diag.coneBuckets[i]++;
    }

    /** Degrees between the view vector and the validated aim point; 180 if there is none. */
    private double offAxisDeg(BlockPos pos) {
        if (pos == null || mc.player == null) return 180.0;
        Vec3 aim = scanner.visibleAimPoint(pos);
        if (aim == null) return 180.0;
        Vec3 eye = mc.player.getEyePosition();
        Vec3 view = mc.player.getViewVector(1.0f);
        return BreakAimConePolicy.offAxisDeg(view.x, view.y, view.z,
            aim.x - eye.x, aim.y - eye.y, aim.z - eye.z);
    }

    /**
     * The angle between the head's own view vector and the aim point the reach check
     * validated, against the configured cone.
     *
     * <p>The aim point rather than the block centre on purpose: that is the spot the
     * crosshair would actually have to rest on for vanilla to break this block, so the
     * cone measures the distance the glide still has to travel and nothing else.
     */
    /**
     * How far the head actually moved since the last offer, in degrees.
     *
     * <p>Measured rather than read off a setting: {@code rotation-speed} governs the walking
     * turn, and the mining glide is time-based and paced by {@code sweep-speed},
     * {@code max-turn-speed} and whatever arc it is on. The angle between consecutive view
     * vectors is the only honest answer, and it is the same arithmetic the off-axis angle uses.
     */
    private double headTravel() {
        if (mc.player == null) return 0;
        Vec3 view = mc.player.getViewVector(1.0f);
        double moved = prevViewValid
            ? BreakAimConePolicy.offAxisDeg(prevViewX, prevViewY, prevViewZ, view.x, view.y, view.z)
            : 0;
        prevViewX = view.x; prevViewY = view.y; prevViewZ = view.z;
        prevViewValid = true;
        return moved;
    }

    /**
     * Send it, and report the break.
     *
     * <p>Runs inside {@code TickEvent.Pre}, i.e. at the head of {@code Minecraft.tick()} and
     * therefore ahead of both {@code handleKeybinds}/{@code continueAttack} (offset 181) and
     * {@code tickEntities}/{@code sendPosition} (offset 244). Vanilla puts digging between
     * those two; this puts it before both, and Grim's {@code Post} check cares only about the
     * side of the flying packet it lands on.
     *
     * <p>Detection is synchronous and exact: {@code startDestroyBlock} runs
     * {@code destroyBlock(pos)} inside the prediction, so the position is already air when the
     * call returns. No next-tick watch, and therefore no way for the position path's breaks to
     * be double-counted against the crosshair watch in {@code SuperMiner}.
     */
    private void send(BlockPos pos, Direction face) {
        if (!live) return;
        if (mc.player == null || mc.level == null || mc.gameMode == null) return;
        // The decision was made at the head of the tick; a block that has gone since is a
        // packet aimed at air, which is precisely what BreakPacketGuard drops and what got
        // this client its AirLiquidBreak alerts.
        if (mc.level.getBlockState(pos).isAir()) return;

        mc.gameMode.startDestroyBlock(pos, face);
        mc.player.swing(InteractionHand.MAIN_HAND);

        if (mc.level.getBlockState(pos).isAir()) {
            if (cfg.diagnostics.get()) diag.pbLanded++;
            onBroke.accept(pos);
        } else if (cfg.diagnostics.get()) {
            // Believed one-shot, did not come off. Vanilla is now holding a half-started
            // break on it, which grindInFlight keeps this driver away from next tick — but a
            // climbing count means oneShot() and startDestroyBlock disagree, and that is a
            // stream of starts the server answers with nothing. It has to be visible.
            diag.pbMisjudged++;
        }
    }
}
