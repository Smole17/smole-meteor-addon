package ru.smole.addon.protocol;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Refuses the digging packets an anticheat reads as "you are breaking air".
 *
 * <p><b>The flag this exists for.</b> GrimAC, on the 26.2 server this addon runs
 * against:
 *
 * <pre>
 * Grim » NeSmole failed AirLiquidBreak (x49) block=air, type=FINISHED_DIGGING
 * </pre>
 *
 * <p>Grim's world copy is not the client's. {@code CheckManagerListener.handleDigging}
 * writes air into it in two places, <em>before</em> anything the client does next:
 *
 * <pre>
 * if (action == FINISHED_DIGGING &amp;&amp; isBreakable(block))   world.updateBlock(pos, 0);
 * if (action == START_DIGGING &amp;&amp; getBlockDamage(...) &gt;= 1) world.updateBlock(pos, 0);
 * </pre>
 *
 * <p>and {@code AirLiquidBreak.onBlockBreak} runs against that copy. Two
 * consequences, and both are packet-shaped rather than world-shaped:
 *
 * <ul>
 *   <li>A second {@code FINISHED_DIGGING} at a position the client already
 *       reported broken flags, every time, because the first one set it to air.
 *       Anything that re-sends a finish on a timer produces one flag per repeat.
 *   <li>A {@code START_DIGGING} + {@code FINISHED_DIGGING} pair on a block the
 *       tool one-shots flags, every time: the start alone already emptied the
 *       position in Grim's copy. Vanilla never emits that pair — an instant break
 *       destroys inside {@code startDestroyBlock} and sends the start only — so
 *       every occurrence is a client-side helper filling in a finish vanilla
 *       would not have sent.
 * </ul>
 *
 * <p><b>Why the guard sits on the wire and not in a module.</b> The packets come
 * from four places that do not know about each other — vanilla's own break flow,
 * {@code BetterMine}'s neighbour burst, {@code SmoleInstaMine}'s timer,
 * {@code SuperNuker}'s region sweep — and SuperMiner adds a fifth by driving the
 * vanilla attack key. Only the send path sees all five.
 *
 * <p><b>The one thing it takes away.</b> A start and a finish for the same
 * position in the same tick is dropped outright, because no vanilla path emits
 * that pair (see the same-tick branch below for the argument). That is the shape
 * every "instamine" helper writes — this addon's own BetterMine burst used to,
 * and Meteor's {@code SpeedMine} still does at {@code destroyProgress > 0.5f} —
 * so those stop working rather than flagging. Each drop is logged by
 * {@link DigPacketFilter}, so a module that goes quiet says why.
 *
 * <p><b>What it will not do.</b> Every drop here has to be a packet the server
 * would have ignored anyway, or mining breaks in a way that is much worse than a
 * flag. That rules out dropping on Grim's other breaking checks: a
 * {@code WrongBreak} (a finish with no start) or a {@code FastBreak} is a packet
 * the server <em>acts</em> on, so suppressing it would silently stop blocks from
 * breaking. {@link DigAction#CANCEL} is never dropped for the same reason — and
 * because {@code AirLiquidBreak} returns early on it regardless.
 *
 * <p>Pure so it can be unit-tested without Minecraft classes; the caller supplies
 * the tick counter, the position key and the {@link DigBlock} facts.
 */
public final class BreakPacketGuard {

    /**
     * How long "the server sees air here" is believed without confirmation.
     *
     * <p>The memory is normally cleared by a server block update
     * ({@link #observeBlockUpdate}), which is what a re-filling mine sends. The
     * timeout only covers the case where no update ever arrives — a chunk
     * unload, a teleport, a dimension the reset missed — and 10 s is long enough
     * that a duplicate finish can never sneak through behind it, short enough
     * that a stale entry cannot veto a real break for a whole session.
     */
    static final int MEMORY_TICKS = 200;

    /** Positions this client has reported broken -> the tick it reported them. */
    private final Map<Long, Long> brokenAt = new HashMap<>();

    /** Positions whose START was itself the break -> the tick it was sent. */
    private final Map<Long, Long> instantStartAt = new HashMap<>();

    /** Every position a START went out for -> the tick it went out on. */
    private final Map<Long, Long> startedAt = new HashMap<>();

    /** Whether the item in hand makes every digging packet illegal by itself. */
    private boolean piercingWeapon;

    /**
     * Tells the guard whether the main hand currently holds a piercing weapon.
     *
     * <p>{@code AirLiquidBreak}'s last clause, added for 1.21.11 clients, flags
     * <em>any</em> start or finish sent while one is held:
     *
     * <pre>
     * || player.inventory.getHeldItem().hasComponent(ComponentTypes.PIERCING_WEAPON)
     *        &amp;&amp; player.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_21_11)
     * </pre>
     *
     * <p>26.2 is past that line, so it always applies here. It is not the block's
     * property and not the packet's, which is why it lives on the guard rather
     * than in {@link DigBlock} — but it is worth honouring: a spear in hand during
     * a mob fight plus an autoclicker is a steady stream of flags for blocks the
     * player was never trying to mine.
     */
    public void holdingPiercingWeapon(boolean holding) {
        this.piercingWeapon = holding;
    }

    /**
     * Rules on one outgoing digging packet.
     *
     * @param tick      a monotonic client-tick counter; only differences matter
     * @param action    the packet's action
     * @param pos       the packet's position, as a key ({@code BlockPos.asLong()})
     * @param block     what the client's world holds at that position <em>now</em>,
     *                  i.e. after any prediction this packet belongs to has run
     * @param predicted whether the packet is being sent from inside vanilla's
     *                  {@code startPrediction} — the discriminator between "air
     *                  because the break just happened" and "air because this was
     *                  aimed at nothing"
     */
    public Verdict inspect(long tick, DigAction action, long pos, DigBlock block, boolean predicted) {
        prune(tick);

        // Grim ignores the cancel, and the server needs it to stop digging.
        if (action == DigAction.CANCEL) return Verdict.ALLOW;

        if (piercingWeapon) return Verdict.DROP_PIERCING_WEAPON;

        // A break never leaves a fluid or a hitboxless block behind, so these
        // read the same before and after the prediction: the packet was aimed
        // at something that cannot be mined.
        if (block.liquid()) return Verdict.DROP_LIQUID;
        if (block.noHitbox()) return Verdict.DROP_NO_HITBOX;

        // "the client claims to have broken an unbreakable block" — the server
        // does not break it either, so the packet is pure violation.
        if (action == DigAction.FINISH && block.unbreakable()) return Verdict.DROP_UNBREAKABLE;

        // Air outside a prediction is a packet aimed at an empty position: no
        // vanilla path can produce one, and the server has nothing to act on.
        if (block.air() && !predicted) return Verdict.DROP_AIR;

        if (action == DigAction.START) {
            // Air here means the prediction destroyed the block inside
            // startDestroyBlock — an instant break. Grim empties the position on
            // this packet, so any finish that follows in the same tick is the
            // pair described in the class doc.
            if (block.air()) instantStartAt.put(pos, tick);
            startedAt.put(pos, tick);
            return Verdict.ALLOW;
        }

        // Both maps say the same thing — "the server has already emptied this
        // position" — and differ only in how it learned that. Keeping them apart
        // is worth one field because the two produce very different bug reports.
        if (instantStartAt.containsKey(pos)) return Verdict.DROP_INSTANT_FINISH;
        if (brokenAt.containsKey(pos)) return Verdict.DROP_ALREADY_BROKEN;

        // No vanilla path finishes a break in the tick it started one. The start
        // branch of startDestroyBlock destroys outright when the block comes off
        // in a single tick and sends the start alone; anything slower cannot have
        // destroyProgress at 1 after the single continueDestroyBlock a tick allows.
        // So a same-tick pair is always a helper faking the finish — and if the
        // block really was a one-shot, Grim emptied the position on the start and
        // the finish flags AirLiquidBreak.
        Long started = startedAt.get(pos);
        if (started != null && started == tick) return Verdict.DROP_SAME_TICK_FINISH;

        brokenAt.put(pos, tick);
        return Verdict.ALLOW;
    }

    /**
     * A block appeared at a position again — the mine refilled, the server
     * rejected the break, a piston pushed one back. Whatever the cause, the
     * position is live again and a fresh break there is legitimate.
     *
     * <p>Only non-air updates clear: the client's own prediction posts an update
     * to air for every block it breaks, and treating that as confirmation would
     * erase the memory the guard is built on.
     */
    public void observeBlockUpdate(long pos, boolean air) {
        if (air) return;
        brokenAt.remove(pos);
        instantStartAt.remove(pos);
    }

    /** Forget everything — a world change invalidates every position key. */
    public void reset() {
        brokenAt.clear();
        instantStartAt.clear();
        startedAt.clear();
    }

    /** Positions currently remembered as broken; for diagnostics and tests. */
    public int remembered() {
        return brokenAt.size() + instantStartAt.size();
    }

    private void prune(long tick) {
        prune(brokenAt, tick);
        prune(instantStartAt, tick);
        prune(startedAt, tick);
    }

    private static void prune(Map<Long, Long> map, long tick) {
        if (map.isEmpty()) return;
        Iterator<Map.Entry<Long, Long>> it = map.entrySet().iterator();
        while (it.hasNext()) {
            long stamp = it.next().getValue();
            // tick < stamp only after a counter reset, which is as stale as it gets.
            if (tick < stamp || tick - stamp > MEMORY_TICKS) it.remove();
        }
    }

    /** What {@link #inspect} decided, and why. */
    public enum Verdict {

        /** Send it. */
        ALLOW("allow"),

        /** Aimed at water or lava. */
        DROP_LIQUID("liquid"),

        /** Aimed at a block Grim gives no hitbox. */
        DROP_NO_HITBOX("no-hitbox"),

        /** A finish on bedrock and friends. */
        DROP_UNBREAKABLE("unbreakable"),

        /** Aimed at an empty position, outside any prediction. */
        DROP_AIR("air"),

        /** A finish for a position this client already reported broken. */
        DROP_ALREADY_BROKEN("already-broken"),

        /** A finish behind a start that was itself the break, with no block since. */
        DROP_INSTANT_FINISH("instant-finish"),

        /** A finish in the same tick as the start for that position. */
        DROP_SAME_TICK_FINISH("same-tick-finish"),

        /** Any dig at all, sent with a piercing weapon in hand. */
        DROP_PIERCING_WEAPON("piercing-weapon");

        private final String label;

        Verdict(String label) {
            this.label = label;
        }

        /** Short token for the drop counter readout. */
        public String label() {
            return label;
        }

        public boolean dropped() {
            return this != ALLOW;
        }
    }
}
