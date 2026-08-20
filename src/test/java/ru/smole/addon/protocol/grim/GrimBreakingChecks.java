package ru.smole.addon.protocol.grim;

import ru.smole.addon.protocol.DigAction;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;

/**
 * A port of GrimAC's block-breaking checks, close enough to the originals to be
 * worth arguing with.
 *
 * <p>Ported from {@code GrimAnticheat/Grim@9eaf917},
 * {@code common/src/main/java/ac/grim/grimac/}:
 *
 * <ul>
 *   <li>{@code events/packets/CheckManagerListener.handleDigging} — the world
 *       model every check runs against, and the order it is updated in
 *   <li>{@code checks/impl/breaking/AirLiquidBreak}
 *   <li>{@code checks/impl/breaking/WrongBreak}
 *   <li>{@code checks/impl/breaking/InvalidBreak}
 *   <li>{@code checks/impl/breaking/PositionBreakB}
 *   <li>{@code checks/impl/breaking/MultiBreak}
 *   <li>{@code checks/impl/breaking/NoSwingBreak}
 *   <li>{@code checks/impl/breaking/FastBreak} — the inter-break delay half
 * </ul>
 *
 * <p>Not ported: {@code FarBreak}, {@code RotationBreak}, {@code PositionBreakA}.
 * All three are ray-trace/eye-position checks about where the player is looking,
 * which is the aim controller's problem and already has its own tests; none of
 * them can be decided from the packet stream alone.
 *
 * <p><b>The point of the port.</b> The client cannot see Grim's world copy, and
 * that copy is the whole reason a break flags: {@code handleDigging} writes air
 * into it on a finish, and <em>also</em> on a start for a block the tool one-shots.
 * Reproducing that here turns "does this packet stream flag?" into a unit test.
 *
 * <p>The one abstraction: {@code BlockBreakSpeed.getBlockDamage} is supplied as a
 * function instead of ported. It is a hundred lines of tool components, tags,
 * enchantments, potion levels and the airborne penalty, and every one of them
 * feeds a single number — how much of the block one tick takes off. That number
 * is what the checks branch on, so the seam sits there.
 */
public final class GrimBreakingChecks {

    /** Grim's client-side view of the world, seeded by the test. */
    private final Map<Long, GrimStateType> world = new HashMap<>();

    /** {@code BlockBreakSpeed.getBlockDamage(player, block)} — damage per tick. */
    private final ToDoubleFunction<GrimStateType> damage;

    private final List<Flag> flags = new ArrayList<>();

    /** {@code GrimPlayer.isExperimentalChecks()} — off in a stock install. */
    private boolean experimentalEnabled;

    // --- AirLiquidBreak state
    private long alTick = Long.MIN_VALUE;
    private boolean alDidLastFlag;
    private long alLastPos;
    private GrimStateType alLastType = GrimStateType.AIR;

    // --- WrongBreak state
    private boolean wbLastWasInstant;
    private Long wbLast, wbLastCancelled, wbLastLast;

    // --- PositionBreakB state
    private Integer pbLastFace;

    // --- MultiBreak / NoSwingBreak state
    private long currentTick = Long.MIN_VALUE;
    private boolean mbHasBroken;
    private int mbLastFace;
    private long mbLastPos;
    private boolean nsSentBreak;
    private boolean nsSentAnimation;

    // --- FastBreak state
    private long fbLastFinishMillis = Long.MIN_VALUE / 4;
    private double fbDelayBalance;

    public GrimBreakingChecks(ToDoubleFunction<GrimStateType> damage) {
        this.damage = damage;
    }

    /**
     * Turn on the checks marked {@code @CheckData(experimental = true)}.
     *
     * <p>It changes more than which alerts print: {@code Check.flag()} returns
     * false for a disabled experimental check, so it also never reaches
     * {@code blockBreak.cancel()} — a disabled MultiBreak lets the packet through
     * to the world update, an enabled one does not.
     */
    public GrimBreakingChecks withExperimentalChecks() {
        experimentalEnabled = true;
        return this;
    }

    /** Seed Grim's world copy. */
    public GrimBreakingChecks with(long pos, GrimStateType type) {
        world.put(pos, type);
        return this;
    }

    public GrimStateType blockAt(long pos) {
        return world.getOrDefault(pos, GrimStateType.AIR);
    }

    /** Every flag raised so far, in order. */
    public List<Flag> flags() {
        return List.copyOf(flags);
    }

    public List<Flag> flagsOf(String check) {
        return flags.stream().filter(f -> f.check().equals(check)).toList();
    }

    /**
     * The flags a default Grim install would actually print.
     *
     * <p>{@code Check.flag()} returns early on
     * {@code experimental && !player.isExperimentalChecks()}, and
     * {@code isExperimentalChecks()} is off unless the server turns it on — which
     * is why the alert that started this reads {@code AirLiquidBreak} with no
     * {@code *} beside it.
     */
    public List<Flag> defaultFlags() {
        return flags.stream().filter(f -> !f.experimental()).toList();
    }

    /** Feed a whole stream, then close the last tick so its per-tick checks run. */
    public void acceptAll(List<GrimDig> packets) {
        packets.forEach(this::accept);
        flushTick();
    }

    /** Run the end-of-tick checks for the tick the last packet was in. */
    public void flushTick() {
        if (nsSentBreak && !nsSentAnimation) flag("NoSwingBreak", "tick=" + currentTick);
        nsSentBreak = nsSentAnimation = false;
        mbHasBroken = false;
    }

    /**
     * {@code CheckManagerListener.handleDigging}: run the checks against the world
     * copy as it stands, then update the copy.
     */
    public void accept(GrimDig dig) {
        rollTick(dig);

        GrimStateType block = blockAt(dig.pos());

        boolean cancelled = airLiquidBreak(dig, block);
        cancelled |= wrongBreak(dig, block);
        cancelled |= invalidBreak(dig);
        positionBreakB(dig);
        cancelled |= multiBreak(dig);
        fastBreak(dig);

        if (dig.action() != DigAction.CANCEL) nsSentBreak = true;
        if (dig.swung()) nsSentAnimation = true;

        if (cancelled) return; // grim cancels the packet: the server never sees it

        if (dig.action() == DigAction.FINISH && isBreakable(block)) {
            world.put(dig.pos(), GrimStateType.AIR);
        }

        // "Instant breaking, no damage means it is unbreakable by creative players"
        if (dig.action() == DigAction.START && damage.applyAsDouble(block) >= 1) {
            world.put(dig.pos(), GrimStateType.AIR);
        }
    }

    /** {@code CheckManagerListener.isBreakable} — the manual filter on FINISH. */
    static boolean isBreakable(GrimStateType type) {
        return !type.isAir() && type.hardness() != -1.0f
            && type != GrimStateType.WATER && type != GrimStateType.LAVA;
    }

    private void rollTick(GrimDig dig) {
        if (dig.tick() == currentTick) return;
        // onPreViaPacketReceive, on a tick (flying) packet
        if (nsSentBreak && !nsSentAnimation) flag("NoSwingBreak", "tick=" + currentTick);
        nsSentBreak = nsSentAnimation = false;
        mbHasBroken = false;
        currentTick = dig.tick();
    }

    // --- AirLiquidBreak ---------------------------------------------------

    private boolean airLiquidBreak(GrimDig dig, GrimStateType block) {
        if (dig.action() != DigAction.START && dig.action() != DigAction.FINISH) return false;

        // "Fixes false from breaking kelp underwater" — two starts in one tick,
        // the second of which sees the water the first left behind.
        if (alTick == dig.tick()
            && alLastPos == dig.pos()
            && !alDidLastFlag
            && alLastType.hardness() == 0.0F
            && alLastType.blastResistance() == 0.0F
            && block == GrimStateType.WATER) {
            return false;
        }
        alTick = dig.tick();
        alLastPos = dig.pos();
        alLastType = block;

        boolean invalid = block == GrimStateType.LIGHT
            || block.isAir()
            || block == GrimStateType.WATER
            || block == GrimStateType.LAVA
            || block == GrimStateType.BUBBLE_COLUMN
            || block == GrimStateType.MOVING_PISTON
            // or the client claims to have broken an unbreakable block
            || (block.hardness() == -1.0f && dig.action() == DigAction.FINISH);

        // if (invalid && flag(...) && shouldModifyPackets()) { didLastFlag = true; cancel(); }
        alDidLastFlag = invalid && flag("AirLiquidBreak",
            "block=" + block.name() + ", type=" + wire(dig.action()));
        return alDidLastFlag;
    }

    // --- WrongBreak (1.14.4+ client branch) --------------------------------

    private boolean wrongBreak(GrimDig dig, GrimStateType block) {
        if (dig.action() == DigAction.START) {
            wbLastWasInstant = damage.applyAsDouble(block) >= 1;
            wbLastCancelled = null;
            wbLastLast = wbLast;
            wbLast = dig.pos();
            return false;
        }

        if (dig.action() == DigAction.CANCEL) {
            // shouldExempt: "The client sometimes sends a weird cancel packet"
            boolean exempt = wbLastLast == null && wbLast != null
                && !(damage.applyAsDouble(block) >= 1); // couldInstantlyBreakBlock
            boolean flagged = false;
            if (!exempt && !same(wbLast, dig.pos())
                && !wbLastWasInstant && same(wbLastCancelled, dig.pos())) {
                flagged = flag("WrongBreak", "action=CANCELLED_DIGGING");
            }
            wbLastCancelled = dig.pos();
            wbLastLast = null;
            wbLast = null;
            return flagged;
        }

        // FINISHED: "when a player looks away from the mined block, they send a
        // cancel, and if they look at it again, they don't send another start."
        if (!same(wbLastCancelled, dig.pos())
            && !wbLastWasInstant
            && !same(wbLast, dig.pos())) {
            return flag("WrongBreak", "action=FINISHED_DIGGING");
        }
        return false;
    }

    // --- InvalidBreak ------------------------------------------------------

    private boolean invalidBreak(GrimDig dig) {
        if (dig.faceId() < 0 || dig.faceId() > 5) {
            return flag("InvalidBreak", "face=" + dig.faceId());
        }
        return false;
    }

    // --- PositionBreakB ----------------------------------------------------

    private void positionBreakB(GrimDig dig) {
        if (dig.action() == DigAction.START && pbLastFace != null && pbLastFace == dig.faceId()) {
            pbLastFace = null;
        }
        if (pbLastFace != null) flag("PositionBreakB", "lastFace=" + pbLastFace);
        if (dig.action() == DigAction.CANCEL) pbLastFace = dig.faceId() == 0 ? null : dig.faceId();
    }

    // --- MultiBreak --------------------------------------------------------

    private boolean multiBreak(GrimDig dig) {
        if (dig.action() == DigAction.CANCEL) return false;

        boolean flagged = false;
        if (mbHasBroken && (dig.faceId() != mbLastFace || dig.pos() != mbLastPos)) {
            flagged = flag("MultiBreak", "pos=" + dig.pos() + ", lastPos=" + mbLastPos);
        }
        mbLastFace = dig.faceId();
        mbLastPos = dig.pos();
        mbHasBroken = true;
        return flagged;
    }

    // --- FastBreak (the START half: 300 ms between breaks) -----------------

    private void fastBreak(GrimDig dig) {
        long millis = dig.tick() * 50;
        if (dig.action() == DigAction.START) {
            double breakDelay = millis - fbLastFinishMillis;
            if (breakDelay >= 275) fbDelayBalance *= 0.9;
            else fbDelayBalance += 300 - breakDelay;

            if (fbDelayBalance > 1000) flag("FastBreak", "delay=" + (long) breakDelay + "ms");
            fbDelayBalance = Math.clamp(fbDelayBalance, -1000, 1000);
        } else if (dig.action() == DigAction.FINISH) {
            fbLastFinishMillis = millis;
        }
    }

    private static boolean same(Long remembered, long pos) {
        return remembered != null && remembered == pos;
    }

    /** {@code @CheckData(experimental = true)} — off unless the server opts in. */
    private static final List<String> EXPERIMENTAL =
        List.of("MultiBreak", "NoSwingBreak", "RotationBreak", "FarBreak");

    /**
     * Records the violation and answers whether Grim would act on it.
     *
     * <p>Mirrors {@code Check.flag()}, which returns false — no alert, no
     * violation, no packet cancel — when the check is experimental and the server
     * has not opted in. The violation is still recorded here so
     * {@link #flags()} can show what an opted-in server would have seen;
     * {@link #defaultFlags()} is the stock-install view.
     */
    private boolean flag(String check, String detail) {
        boolean experimental = EXPERIMENTAL.contains(check);
        flags.add(new Flag(check, detail, experimental));
        return !experimental || experimentalEnabled;
    }

    /** Grim's name for the action, as it appears in an alert. */
    static String wire(DigAction action) {
        return switch (action) {
            case START -> "START_DIGGING";
            case CANCEL -> "CANCELLED_DIGGING";
            case FINISH -> "FINISHED_DIGGING";
        };
    }

    /** One violation, shaped like the alert line it would print. */
    public record Flag(String check, String detail, boolean experimental) {
        @Override
        public String toString() {
            return check + (experimental ? "*" : "") + " " + detail;
        }
    }
}
