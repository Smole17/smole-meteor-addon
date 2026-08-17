package ru.smole.addon.feature.superminer.runtime;

import meteordevelopment.meteorclient.utils.player.ChatUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import ru.smole.addon.feature.superminer.BreakGatePolicy;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Observation mode: SuperMiner controls nothing; it just measures the player
 * mining by hand and prints one line/second so the manual technique (that hits
 * ~20 BPS) can be captured and compared to the bot.
 *
 * <p><b>Every token here exists to answer a question about a specific knob in the
 * bot.</b> That is the whole design rule for this class: a measurement of a human
 * that no bot decision can be read against is decoration. The 2026-08-04 side-by-side
 * had six metrics of which three were comparable, which was enough to locate the bot's
 * losses (see DeadAimPolicy) and not nearly enough to say what a human does instead.
 * The mapping, token by token:
 *
 * <table>
 *   <caption>what each measurement decides</caption>
 *   <tr><td>{@code hd still/glide/snap}</td><td>whether the sweep should glide or snap
 *       — the bot's mean head speed proved uncorrelated with BPS, so only the SHAPE
 *       of the motion is left to compare</td></tr>
 *   <tr><td>{@code yaw}</td><td>{@code sweep-arc} (bot: 45 degrees half-width). How
 *       wide a sector does a human actually work in one second?</td></tr>
 *   <tr><td>{@code pitch}</td><td>{@code min-pitch}/{@code max-pitch} clamps and the
 *       ceiling-reach exemption. The bot's worst windows were steep-up aims.</td></tr>
 *   <tr><td>{@code spd}, {@code sprint}</td><td>the creep, which pushes forward at
 *       walk pace with sprint forced OFF. Does a human cover ground faster?</td></tr>
 *   <tr><td>{@code air}, {@code takeoff}, {@code Yrng}</td><td>the reported technique
 *       of jumping nonstop to climb onto each cleared layer. Net {@code dY} alone
 *       cannot see it — a jumper returns to the same Y every hop.</td></tr>
 *   <tr><td>{@code col}, {@code dy}, {@code dist}</td><td>the shape of the hole and
 *       how far out the mass being worked is, against the bot's {@code shape}.</td></tr>
 *   <tr><td>{@code tgt}</td><td>retarget cadence, against the bot's
 *       {@code eases/blk}: how many distinct blocks does a human's crosshair visit
 *       per second, and how many of those does it break?</td></tr>
 *   <tr><td>{@code dead}</td><td>the human's own version of the bot's {@code wl}: a
 *       held attack key that broke nothing, split by whether the crosshair was on a
 *       block or on air, and tallied BY TYPE. If a human loses ticks to the same
 *       WorldGuard-protected rim, that share of the bot's loss is not recoverable and
 *       the search moves elsewhere.</td></tr>
 * </table>
 *
 * <p>Self-contained on purpose: it reads the live player only, touches none of
 * the miner's own state, and must never write an input. The whole value of the
 * mode is that it is a measurement of a human, uncontaminated by the bot.
 */
public final class ManualObserver {

    private final Minecraft mc = Minecraft.getInstance();

    private long winStartMs = 0;
    private int ticks = 0, attackHeldTicks = 0, movingTicks = 0, onBlockTicks = 0;
    private int broke = 0;
    private BlockPos lastCrosshair = null;
    private double headTravelDeg = 0;
    private float lastYaw = 0, lastPitch = 0;
    private boolean haveLast = false;

    /** Ticks the attack key was held, the crosshair was on a block, and nothing broke —
     *  and the same for the crosshair on air. Split because they mean opposite things:
     *  on a block is dwelling on mass that will not break, on air is transit. */
    private int deadOnBlockTicks = 0, deadOnAirTicks = 0;
    /** What the dead-on-block ticks were resting on, by block id. Rendered with the
     *  bot's own {@link BreakGatePolicy#typeTally} so the two tallies read alike. */
    private final Map<String, Integer> deadTypes = new HashMap<>();
    /** Per-tick head-motion shape, in {@link MinerDiagnostics}'s units and thresholds. */
    private int headStillTicks = 0, headGlideTicks = 0, headSnapTicks = 0;
    /** Yaw travel accumulated UNWRAPPED, so the working sector is measured as a real
     *  range rather than collapsing across the +/-180 seam. Span = max - min. */
    private double unwrappedYaw = 0, yawMin = 0, yawMax = 0;
    private float pitchMin = 0, pitchMax = 0;
    private boolean havePitchRange = false;
    /** Movement: key ticks say a key is DOWN, which is not the same as going anywhere —
     *  the bot's body-pin bug was exactly that gap. {@code travelled} is measured. */
    private double travelled = 0, lastX = 0, lastZ = 0;
    private boolean haveLastPos = false;
    private int sprintTicks = 0, airTicks = 0, takeoffs = 0, jumpTicks = 0;
    private boolean wasOnGround = true;
    private double startY = Double.NaN, endY = Double.NaN, yMin = 0, yMax = 0;
    private boolean haveYRange = false;
    /** Feet-relative, exactly as the bot's {@code shape} census is, so the two compare.
     *  Both are contaminated the same way by a moving body, which is the point. */
    private final int[] shapeDy = new int[4];
    private final Set<Long> shapeColumns = new HashSet<>();
    private double breakDistSum = 0;
    private int breakDistN = 0;
    /** Distinct blocks the crosshair came to rest on — the retarget cadence. */
    private int crosshairChanges = 0;

    public void reset() {
        winStartMs = 0;
        haveLast = false;
        haveLastPos = false;
        wasOnGround = true;
        lastCrosshair = null;
        ticks = attackHeldTicks = movingTicks = onBlockTicks = broke = 0;
        headTravelDeg = 0;
        clearWindow();
    }

    private void clearWindow() {
        deadOnBlockTicks = deadOnAirTicks = 0;
        deadTypes.clear();
        headStillTicks = headGlideTicks = headSnapTicks = 0;
        unwrappedYaw = yawMin = yawMax = 0;
        havePitchRange = false;
        travelled = 0;
        sprintTicks = airTicks = takeoffs = jumpTicks = 0;
        startY = endY = Double.NaN;
        haveYRange = false;
        Arrays.fill(shapeDy, 0);
        shapeColumns.clear();
        breakDistSum = 0;
        breakDistN = 0;
        crosshairChanges = 0;
    }

    public void tick() {
        if (mc.options == null || mc.player == null || mc.level == null) return;
        long now = MinerClock.nowMs();
        if (winStartMs == 0) {
            winStartMs = now;
            lastYaw = mc.player.getYRot();
            lastPitch = mc.player.getXRot();
            haveLast = true;
        }
        ticks++;
        boolean attackHeld = mc.options.keyAttack.isDown();
        if (attackHeld) attackHeldTicks++;
        if (isPlayerMoving()) movingTicks++;
        if (mc.options.keySprint.isDown() || mc.player.isSprinting()) sprintTicks++;
        if (mc.options.keyJump.isDown()) jumpTicks++;

        // Airborne share and TAKEOFFS. A player holding the jump key nonstop reads
        // `jmp 20` whether they are bunny-hopping across a face or standing under a
        // ceiling, so the edge count is what actually measures the technique.
        boolean onGround = mc.player.onGround();
        if (!onGround) airTicks++;
        if (wasOnGround && !onGround) takeoffs++;
        wasOnGround = onGround;

        // Vertical: net drift AND range. A jumper's net is zero and its range is ~1.2;
        // a climber's net is the layers gained. One number cannot say which.
        double py = mc.player.getY();
        if (Double.isNaN(startY)) startY = py;
        endY = py;
        if (!haveYRange) {
            yMin = yMax = py;
            haveYRange = true;
        } else {
            yMin = Math.min(yMin, py);
            yMax = Math.max(yMax, py);
        }

        // Ground actually covered, not keys held down.
        double px = mc.player.getX(), pz = mc.player.getZ();
        if (haveLastPos) travelled += Math.hypot(px - lastX, pz - lastZ);
        lastX = px;
        lastZ = pz;
        haveLastPos = true;

        // Head sweep speed from the player's real look.
        float y = mc.player.getYRot(), p = mc.player.getXRot();
        if (haveLast) {
            float dy = Mth.wrapDegrees(y - lastYaw);
            float dp = p - lastPitch;
            double step = Math.hypot(dy, dp);
            headTravelDeg += step;
            // Same thresholds as MinerDiagnostics, or the two lines do not compare.
            if (step < MinerDiagnostics.HEAD_STILL_DEG) headStillTicks++;
            else if (step > MinerDiagnostics.HEAD_SNAP_DEG) headSnapTicks++;
            else headGlideTicks++;
            unwrappedYaw += dy;
            yawMin = Math.min(yawMin, unwrappedYaw);
            yawMax = Math.max(yawMax, unwrappedYaw);
        }
        if (!havePitchRange) {
            pitchMin = pitchMax = p;
            havePitchRange = true;
        } else {
            pitchMin = Math.min(pitchMin, p);
            pitchMax = Math.max(pitchMax, p);
        }
        lastYaw = y;
        lastPitch = p;
        haveLast = true;

        // The block the player's crosshair (vanilla pick) rests on, and breaks.
        BlockPos cross = null;
        if (mc.hitResult != null && mc.hitResult.getType() == HitResult.Type.BLOCK) {
            cross = ((BlockHitResult) mc.hitResult).getBlockPos();
            onBlockTicks++;
        }
        if (cross != null && !cross.equals(lastCrosshair)) crosshairChanges++;

        boolean brokeThisTick = lastCrosshair != null && !lastCrosshair.equals(cross)
            && mc.level.getBlockState(lastCrosshair).isAir();
        if (brokeThisTick) {
            broke++;
            BlockPos feet = mc.player.blockPosition();
            int dx = lastCrosshair.getX() - feet.getX();
            int dy = lastCrosshair.getY() - feet.getY();
            int dz = lastCrosshair.getZ() - feet.getZ();
            shapeDy[dy < 0 ? 0 : dy >= 2 ? 3 : dy + 1]++;   // below | feet | +1 | +2 and up
            shapeColumns.add((((long) dx) << 32) ^ (dz & 0xffffffffL));
            breakDistSum += Math.sqrt((double) dx * dx + (double) dy * dy + (double) dz * dz);
            breakDistN++;
        } else if (attackHeld) {
            // A held key that produced nothing. WHERE it was pointing is the whole
            // question: the bot loses its ticks resting on protected mass, and until this
            // was measured there was no way to know whether a human loses the same ticks
            // the same way or simply never points there.
            if (cross != null) {
                deadOnBlockTicks++;
                String id = BuiltInRegistries.BLOCK.getKey(mc.level.getBlockState(cross).getBlock()).toString();
                deadTypes.merge(id, 1, Integer::sum);
            } else {
                deadOnAirTicks++;
            }
        }
        lastCrosshair = cross;

        long elapsed = now - winStartMs;
        if (elapsed < 1000) return;

        double bps = broke * 1000.0 / elapsed;
        double headDegPerSec = headTravelDeg * 1000.0 / elapsed;
        int held = ticks > 0 ? attackHeldTicks * 100 / ticks : 0;
        int moving = ticks > 0 ? movingTicks * 100 / ticks : 0;
        int onBlock = ticks > 0 ? onBlockTicks * 100 / ticks : 0;
        int sprintPct = ticks > 0 ? sprintTicks * 100 / ticks : 0;
        int airPct = ticks > 0 ? airTicks * 100 / ticks : 0;
        double speed = travelled * 1000.0 / elapsed;
        double meanDist = breakDistN > 0 ? breakDistSum / breakDistN : 0;
        double dY = (Double.isNaN(startY) || Double.isNaN(endY)) ? 0 : endY - startY;
        double yRange = haveYRange ? yMax - yMin : 0;
        ChatUtils.info("[SM observe %.1fs] YOU: %.1f BPS | attack-held %d%% | head %.0f deg/s | "
                + "moving %d%% | crosshair-on-block %d%% | ticks %d "
                + "| hd %d/%d/%d | yaw %.0f pitch %.0f..%.0f "
                + "| spd %.1f b/s sprint %d%% | air %d%% jmp %d takeoff %d dY %+.1f Yrng %.1f "
                + "| shape %dcol dy %d/%d/%d/%d dist %.1f | tgt %d "
                + "| dead blk %d air %d%s",
            elapsed / 1000.0, bps, held, headDegPerSec, moving, onBlock, ticks,
            headStillTicks, headGlideTicks, headSnapTicks,
            yawMax - yawMin, pitchMin, pitchMax,
            speed, sprintPct, airPct, jumpTicks, takeoffs, dY, yRange,
            shapeColumns.size(), shapeDy[0], shapeDy[1], shapeDy[2], shapeDy[3], meanDist,
            crosshairChanges,
            deadOnBlockTicks, deadOnAirTicks, BreakGatePolicy.typeTally(deadTypes));

        winStartMs = now;
        ticks = attackHeldTicks = movingTicks = onBlockTicks = 0;
        broke = 0;
        headTravelDeg = 0;
        clearWindow();
    }

    private boolean isPlayerMoving() {
        if (mc.options == null) return false;
        return mc.options.keyUp.isDown() || mc.options.keyDown.isDown()
            || mc.options.keyLeft.isDown() || mc.options.keyRight.isDown();
    }
}
