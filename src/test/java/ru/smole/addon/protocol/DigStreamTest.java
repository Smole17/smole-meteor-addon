package ru.smole.addon.protocol;

import org.junit.jupiter.api.Test;
import ru.smole.addon.protocol.grim.GrimBreakingChecks;
import ru.smole.addon.protocol.grim.GrimDig;
import ru.smole.addon.protocol.grim.GrimStateType;
import ru.smole.addon.feature.superminer.BreakerArbiterPolicy;

import java.util.ArrayList;
import java.util.List;
import java.util.function.ToDoubleFunction;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The packet streams this addon actually writes, run through the
 * {@linkplain GrimBreakingChecks ported GrimAC checks}.
 *
 * <p>Each stream is a transcription of one emitter, in wire order, with the
 * client-side facts each packet carried when it reached
 * {@code Connection.send} — which is exactly what {@link BreakPacketGuard} gets
 * to see. So a test here answers two questions at once: does the server flag
 * this, and does the guard stop it before it can.
 *
 * <p>The tool is a one-shot: on the mine this addon runs on, the pickaxe takes
 * ordinary stone off in a single tick, which is the condition
 * {@code CheckManagerListener} empties Grim's world copy on
 * {@code START_DIGGING} for. Nothing here flags without that, and everything
 * flagged in the wild had it.
 */
class DigStreamTest {

    /** The block under the crosshair. */
    private static final long CROSSHAIR = 10L;

    /** One of the extra blocks BetterMine picks off the reach ray. */
    private static final long NEIGHBOUR = 11L;

    /** A block the same tool needs several ticks on. */
    private static final long SLOW = 12L;

    /** Grindable blocks and one-shot blocks for the named-break streams. */
    private static final long GRIND_RUN = 200L, NAMED_RUN = 300L;

    /** Two runs of one-shot blocks, for the two apertures sharing a tick. */
    private static final long MULTI_NAMED = 400L, MULTI_CROSS = 500L;

    /** The same two apertures again, for the streams the break GATE writes. */
    private static final long GATE_NAMED = 600L, GATE_VANILLA = 700L;

    /** Ticks the tool spends grinding one of them. */
    private static final int GRIND_TICKS = 10;

    /** Empty space — a nuker sweeping a region hits plenty of it. */
    private static final long EMPTY_A = 20L, EMPTY_B = 21L;

    /**
     * {@code BlockBreakSpeed.getBlockDamage} for the pickaxe this addon mines
     * with: stone comes off in one tick, deepslate does not.
     */
    private static final ToDoubleFunction<GrimStateType> TOOL =
        type -> type == GrimStateType.STONE ? 1.5 : 0.2;

    /** One packet on the wire, plus what the client knew when it wrote it. */
    private record Sent(GrimDig dig, DigBlock client, boolean predicted) {}

    // --- the emitters -------------------------------------------------------

    /**
     * Vanilla breaking a block that takes a few ticks: start, then a finish once
     * {@code destroyProgress} crosses 1. The finish reports air because
     * {@code continueDestroyBlock} runs {@code destroyBlock} inside the same
     * prediction that produces the packet.
     */
    private static List<Sent> vanillaSlowBreak() {
        return List.of(
            new Sent(GrimDig.start(0, SLOW), DigBlock.SOLID, true),
            new Sent(GrimDig.finish(6, SLOW), DigBlock.AIR, true));
    }

    /** Vanilla breaking a one-shot block: a start, and nothing else, ever. */
    private static List<Sent> vanillaInstantBreak() {
        return List.of(new Sent(GrimDig.start(0, CROSSHAIR), DigBlock.AIR, true));
    }

    /**
     * BetterMine's neighbour burst as {@code ClientPlayerInteractionManagerMixin}
     * used to write it: inside the predictive action, so ahead of the crosshair's
     * own start, and as a start/finish pair per neighbour. The client's world is
     * untouched at the neighbour — the mixin set the breaking animation there and
     * nothing else — so it still reads solid on both packets.
     */
    private static List<Sent> betterMineBefore() {
        return List.of(
            new Sent(GrimDig.start(40, NEIGHBOUR), DigBlock.SOLID, true),
            new Sent(GrimDig.finish(40, NEIGHBOUR), DigBlock.SOLID, true),
            new Sent(GrimDig.start(40, CROSSHAIR), DigBlock.AIR, true));
    }

    /**
     * The same burst as the mixin writes it now: the crosshair's start first, then
     * one start per neighbour and no finish at all. The server breaks a one-shot
     * block on the start by itself, which is what made the finish redundant as
     * well as fatal.
     */
    private static List<Sent> betterMineAfter() {
        return List.of(
            new Sent(GrimDig.start(40, CROSSHAIR), DigBlock.AIR, true),
            new Sent(GrimDig.start(40, NEIGHBOUR), DigBlock.SOLID, false));
    }

    /**
     * SmoleInstaMine before its target was parked: a finish every tick at the last
     * {@code StartBreakingBlockEvent} position, at the default delay of 0, whether
     * or not anything is still there. The client's world catches up two ticks
     * later when the server's block change lands.
     */
    private static List<Sent> instaMineBefore() {
        List<Sent> stream = new ArrayList<>();
        stream.add(new Sent(GrimDig.start(0, SLOW), DigBlock.SOLID, true));
        for (int tick = 1; tick <= 5; tick++) {
            stream.add(new Sent(GrimDig.finish(tick, SLOW),
                tick < 3 ? DigBlock.SOLID : DigBlock.AIR, false));
        }
        return stream;
    }

    /** ...and after: the target is parked the moment the client sees air. */
    private static List<Sent> instaMineAfter() {
        return List.of(
            new Sent(GrimDig.start(0, SLOW), DigBlock.SOLID, true),
            new Sent(GrimDig.finish(1, SLOW), DigBlock.SOLID, false),
            new Sent(GrimDig.finish(2, SLOW), DigBlock.SOLID, false));
    }

    /**
     * SuperMiner holding the attack key while the humanised head glides across a
     * face. It writes no packets of its own — vanilla does, and
     * {@code continueDestroyBlock} restarts the dig every time the crosshair
     * leaves the block, which is an abort for the old position and a start for the
     * new one, both carrying the <em>new</em> block's face.
     */
    private static List<Sent> superMinerSweep() {
        return List.of(
            new Sent(GrimDig.start(0, SLOW), DigBlock.SOLID, true),
            // the head grazes a neighbour...
            new Sent(GrimDig.cancel(3, SLOW), DigBlock.SOLID, false),
            new Sent(GrimDig.start(3, NEIGHBOUR), DigBlock.SOLID, true),
            // ...and comes back
            new Sent(GrimDig.cancel(5, NEIGHBOUR), DigBlock.SOLID, false),
            new Sent(GrimDig.start(5, SLOW), DigBlock.SOLID, true),
            new Sent(GrimDig.finish(11, SLOW), DigBlock.AIR, true));
    }

    /**
     * SuperMiner on the blocks its tool one-shots — the case the sweep prefers.
     * Vanilla destroys inside {@code startDestroyBlock} and sends the start alone,
     * so a whole run of breaks carries no finish at all.
     */
    private static List<Sent> superMinerInstantRun() {
        List<Sent> stream = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            stream.add(new Sent(GrimDig.start(i * 5L, 100 + i), DigBlock.AIR, true));
        }
        return stream;
    }

    /**
     * SuperMiner's NAMED break chasing a grind, with no stand-off — what
     * {@code PositionBreaker} wrote before {@code FastBreakCooldownPolicy}.
     *
     * <p>{@code startDestroyBlock} never reads {@code destroyDelay}, which is the fact the
     * whole named-break design rests on and also the hole: vanilla grinds a block out and
     * this driver names the next one a single tick later, where a vanilla client waits six.
     * The one-shot STARTs themselves are invisible to {@code FastBreak} — it stamps
     * {@code lastFinishBreak} only on a FINISHED_DIGGING — but each one is MEASURED against
     * the grind that preceded it, and below 275 ms the balance has no decay term.
     *
     * <p>{@code period} is what separates the two questions this can answer. A grind START is
     * itself measured against the previous FINISH, so on a face where grinds are far apart
     * that START arrives late, decays the balance by a tenth, and can hold a too-short gap
     * down all by itself. Back to back it cannot, and the gap has to stand on its own.
     *
     * @param gapTicks ticks between the grind's finish and the named start
     * @param period   ticks from one grind starting to the next
     */
    private static List<Sent> namedBreakAfterGrind(int gapTicks, int period) {
        List<Sent> stream = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            long t0 = (long) i * period;
            stream.add(new Sent(GrimDig.start(t0, GRIND_RUN + i), DigBlock.SOLID, true));
            stream.add(new Sent(GrimDig.finish(t0 + GRIND_TICKS, GRIND_RUN + i),
                DigBlock.AIR, true));
            stream.add(new Sent(GrimDig.start(t0 + GRIND_TICKS + gapTicks, NAMED_RUN + i),
                DigBlock.AIR, true));
        }
        return stream;
    }

    /** Grinds arriving as fast as this face allows — no idle gap to decay the balance. */
    private static int backToBack(int gapTicks) {
        return GRIND_TICKS + gapTicks + 1;
    }

    /**
     * Two breakers inside one movement window: the named break beside vanilla's.
     *
     * <p>Both are one-shot blocks and both therefore carry a START and nothing else, and the
     * positions are always distinct — {@code PositionBreakPolicy} refuses the block vanilla is
     * taking, and naming it would be a START at a position Grim has already emptied.
     *
     * <p>Written as two digs in ONE tick, which is where the pair sat while the named break
     * left from {@code TickEvent.Pre}, ahead of {@code handleKeybinds}. It leaves from
     * {@code SendMovementPacketsEvent.Post} now, so the same collision reaches the wire as
     * {@code named(N)} beside {@code vanilla(N+1)} instead — two ticks, still one window; see
     * {@link #gateStream}. What Grim counts is the window, so this stream is still the shape
     * of the cost.
     */
    private static List<Sent> superMinerMultiBreak() {
        List<Sent> stream = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            long tick = i * 2L;
            stream.add(new Sent(GrimDig.start(tick, MULTI_NAMED + i), DigBlock.AIR, true));
            stream.add(new Sent(GrimDig.start(tick, MULTI_CROSS + i)
                .withFace(GrimDig.NORTH), DigBlock.AIR, true));
        }
        return stream;
    }

    /** SuperNuker with {@code include-air}: raw packets over a region. */
    private static List<Sent> superNukerOverAir() {
        return List.of(
            new Sent(GrimDig.start(0, EMPTY_A), DigBlock.AIR, false),
            new Sent(GrimDig.finish(0, EMPTY_B), DigBlock.AIR, false));
    }

    // --- the reported flag --------------------------------------------------

    /**
     * The line that started this:
     * {@code Grim » NeSmole failed AirLiquidBreak (x49) block=air, type=FINISHED_DIGGING}.
     */
    @Test
    void the_old_better_mine_burst_reproduces_the_reported_alert() {
        assertEquals(
            List.of("AirLiquidBreak block=air, type=FINISHED_DIGGING"),
            defaultFlags(raw(betterMineBefore())),
            "the start already emptied the neighbour in Grim's world copy");
    }

    @Test
    void the_new_better_mine_burst_raises_nothing_a_stock_grim_would_print() {
        assertEquals(List.of(), defaultFlags(raw(betterMineAfter())));
    }

    @Test
    void and_the_guard_would_have_stopped_the_old_one_anyway() {
        assertEquals(List.of(), defaultFlags(throughGuard(betterMineBefore())));
    }

    /**
     * Two blocks in one movement tick is what BetterMine <em>is</em>; no packet
     * arrangement hides it. It costs nothing on a stock server because MultiBreak
     * is {@code experimental}, and this test exists so that stays a deliberate
     * trade rather than a surprise.
     */
    @Test
    void what_better_mine_still_trips_is_the_experimental_multi_break() {
        GrimBreakingChecks grim = seeded().withExperimentalChecks();
        grim.acceptAll(throughGuard(betterMineAfter()));

        assertEquals(1, grim.flagsOf("MultiBreak").size());
        assertTrue(grim.flagsOf("AirLiquidBreak").isEmpty());
    }

    // --- the repeat-finish emitter -----------------------------------------

    @Test
    void the_old_insta_mine_timer_flags_once_per_repeat() {
        List<GrimBreakingChecks.Flag> flags = flags(raw(instaMineBefore()));

        assertEquals(4, flags.stream().filter(f -> f.check().equals("AirLiquidBreak")).count(),
            "the first finish is legal; every one after it is aimed at air");
    }

    /**
     * Parking the target on air is not enough on its own: the client's world only
     * catches up when the server's block change lands, so the module keeps firing
     * for as long as the round trip takes. The guard is what closes that window —
     * its memory is what the client <em>told</em> the server, not what the client
     * can see.
     */
    @Test
    void parking_the_target_shortens_the_repeat_but_the_guard_is_what_ends_it() {
        assertEquals(List.of("AirLiquidBreak block=air, type=FINISHED_DIGGING"),
            defaultFlags(raw(instaMineAfter())));

        assertEquals(List.of(), defaultFlags(throughGuard(instaMineAfter())));
    }

    @Test
    void and_the_guard_stops_the_repeats_by_itself() {
        List<GrimDig> survivors = throughGuard(instaMineBefore());

        assertEquals(2, survivors.size(), "one start, one finish");
        assertEquals(List.of(), defaultFlags(survivors));
    }

    // --- SuperMiner ---------------------------------------------------------

    /**
     * The module named in the report writes nothing a stock Grim objects to. What
     * flagged came from the helpers riding along with it — which is why the fix
     * is on the send path rather than in the miner.
     */
    @Test
    void the_super_miner_sweep_flags_nothing_and_loses_nothing_to_the_guard() {
        assertEquals(List.of(), defaultFlags(raw(superMinerSweep())));
        assertEquals(raw(superMinerSweep()), throughGuard(superMinerSweep()));
    }

    @Test
    void a_run_of_one_shot_breaks_carries_no_finish_to_flag() {
        GrimBreakingChecks grim = seededRun().withExperimentalChecks();
        grim.acceptAll(raw(superMinerInstantRun()));

        assertEquals(List.of(), grim.flags().stream().map(Object::toString).toList());
        assertEquals(raw(superMinerInstantRun()), throughGuard(superMinerInstantRun()));
    }

    // --- the rest -----------------------------------------------------------

    @Test
    void ordinary_vanilla_breaking_passes_the_guard_and_flags_nothing() {
        assertEquals(raw(vanillaSlowBreak()), throughGuard(vanillaSlowBreak()));
        assertEquals(List.of(), defaultFlags(throughGuard(vanillaSlowBreak())));

        assertEquals(raw(vanillaInstantBreak()), throughGuard(vanillaInstantBreak()));
        assertEquals(List.of(), defaultFlags(throughGuard(vanillaInstantBreak())));
    }

    @Test
    void a_nuker_pointed_at_empty_space_gets_nothing_past_the_guard() {
        assertFalse(defaultFlags(raw(superNukerOverAir())).isEmpty());

        assertEquals(List.of(), throughGuard(superNukerOverAir()));
    }

    /**
     * A mine that refills under the crosshair is the normal case on this server,
     * and the guard has to let the second break through — its whole memory is
     * "the server has nothing there", and a block update says otherwise.
     */
    @Test
    void a_refilled_block_can_be_broken_again() {
        BreakPacketGuard guard = new BreakPacketGuard();

        assertFalse(guard.inspect(0, DigAction.START, CROSSHAIR, DigBlock.SOLID, true).dropped());
        assertFalse(guard.inspect(6, DigAction.FINISH, CROSSHAIR, DigBlock.AIR, true).dropped());

        guard.observeBlockUpdate(CROSSHAIR, false); // the mine reset

        assertFalse(guard.inspect(40, DigAction.START, CROSSHAIR, DigBlock.SOLID, true).dropped());
        assertFalse(guard.inspect(46, DigAction.FINISH, CROSSHAIR, DigBlock.AIR, true).dropped());
    }

    // --- harness ------------------------------------------------------------

    private static GrimBreakingChecks seeded() {
        return new GrimBreakingChecks(TOOL)
            .with(CROSSHAIR, GrimStateType.STONE)
            .with(NEIGHBOUR, GrimStateType.STONE)
            .with(SLOW, GrimStateType.DEEPSLATE);
    }

    /** The world for {@link #superMinerInstantRun()}: eight stone blocks in a row. */
    private static GrimBreakingChecks seededRun() {
        GrimBreakingChecks grim = seeded();
        for (int i = 0; i < 8; i++) grim.with(100 + i, GrimStateType.STONE);
        return grim;
    }

    /** The world for {@link #namedBreakAfterGrind(int)}: grindable blocks and one-shots. */
    private static GrimBreakingChecks seededNamed() {
        GrimBreakingChecks grim = seeded();
        for (int i = 0; i < 12; i++) {
            grim.with(GRIND_RUN + i, GrimStateType.DEEPSLATE);
            grim.with(NAMED_RUN + i, GrimStateType.STONE);
            grim.with(MULTI_NAMED + i, GrimStateType.STONE);
            grim.with(MULTI_CROSS + i, GrimStateType.STONE);
        }
        return grim;
    }

    private static List<String> namedFlags(int gapTicks, int period) {
        GrimBreakingChecks grim = seededNamed();
        grim.acceptAll(raw(namedBreakAfterGrind(gapTicks, period)));
        return grim.defaultFlags().stream().map(Object::toString).toList();
    }

    private static List<GrimDig> raw(List<Sent> stream) {
        return stream.stream().map(Sent::dig).toList();
    }

    private static List<GrimDig> throughGuard(List<Sent> stream) {
        BreakPacketGuard guard = new BreakPacketGuard();
        List<GrimDig> survivors = new ArrayList<>();
        for (Sent sent : stream) {
            BreakPacketGuard.Verdict verdict = guard.inspect(
                sent.dig().tick(), sent.dig().action(), sent.dig().pos(), sent.client(), sent.predicted());
            if (!verdict.dropped()) survivors.add(sent.dig());
        }
        return survivors;
    }

    private static List<GrimBreakingChecks.Flag> flags(List<GrimDig> stream) {
        GrimBreakingChecks grim = seeded();
        grim.acceptAll(stream);
        return grim.flags();
    }

    private static List<String> defaultFlags(List<GrimDig> stream) {
        GrimBreakingChecks grim = seeded();
        grim.acceptAll(stream);
        return grim.defaultFlags().stream().map(Object::toString).toList();
    }

    // --- the named break and Grim's inter-break cadence ---------------------

    /**
     * The hole {@link ru.smole.addon.feature.superminer.FastBreakCooldownPolicy} closes.
     * {@code FastBreak} is armed in a stock install — it carries no
     * {@code experimental = true}, unlike {@code MultiBreak} — so this is a flag the operator
     * would actually have seen.
     */
    @Test
    void a_named_break_one_tick_behind_a_grind_flags_a_stock_grim() {
        List<String> flags = namedFlags(1, 20);
        assertFalse(flags.isEmpty(),
            "below 275 ms FastBreak's delay balance has no decay term at all");
        assertTrue(flags.stream().allMatch(f -> f.startsWith("FastBreak")),
            "and nothing else about the stream is wrong: " + flags);
    }

    /**
     * Four ticks survives a leisurely face and fails a dense one, which is the whole reason
     * the stand-off is not tuned down to it. At {@code period} 20 the next grind's own START
     * lands 500 ms after the last finish and decays the balance by a tenth every cycle, and
     * that decay — not the gap — is what holds 250 ms down. Take it away and the gap has to
     * carry itself, and it cannot.
     */
    @Test
    void a_four_tick_stand_off_survives_only_while_something_else_pays_for_it() {
        assertEquals(List.of(), namedFlags(4, 20),
            "the intervening grind START is what decays this, not the gap");
        assertFalse(namedFlags(4, backToBack(4)).isEmpty(),
            "with grinds back to back, 250 ms accumulates without bound");
    }

    /**
     * Six ticks is 300 ms, which is exactly what vanilla's own {@code destroyDelay = 5} plus
     * the finish tick spends. It is the shortest stand-off whose balance decays instead of
     * growing, so it needs nothing else to pay for it — which is why
     * {@code FastBreakCooldownPolicy.MIN_GAP_MS} is that and not 275.
     */
    @Test
    void vanillas_own_six_ticks_never_flag_at_any_grind_density() {
        assertEquals(List.of(), namedFlags(6, 20));
        assertEquals(List.of(), namedFlags(6, backToBack(6)));
    }

    // --- two breakers, one window -------------------------------------------

    /**
     * What two breakers in one window cost on a stock server: nothing that prints. Every check
     * armed by default is satisfied — the positions are distinct and solid
     * ({@code AirLiquidBreak}), only STARTs are sent so {@code WrongBreak} and
     * {@code PositionBreakB} never reach their branches, no FINISH is emitted so
     * {@code FastBreak} has nothing to measure against, and the faces are valid.
     */
    @Test
    void two_one_shot_breaks_in_one_tick_raise_nothing_a_stock_grim_would_print() {
        GrimBreakingChecks grim = seededNamed();
        grim.acceptAll(raw(superMinerMultiBreak()));
        assertEquals(List.of(), grim.defaultFlags().stream().map(Object::toString).toList());
    }

    /**
     * ...and what it DOES cost, so the trade stays deliberate rather than a surprise: one
     * {@code MultiBreak} per shared window. The check carries {@code experimental = true}, so
     * {@code Check.flag()} returns false on a stock install and it neither alerts nor cancels
     * — but a server can switch experimental checks on, and this is the whole of what such a
     * server would see.
     */
    @Test
    void what_multi_break_trips_is_the_experimental_check_and_only_that() {
        GrimBreakingChecks grim = seededNamed().withExperimentalChecks();
        grim.acceptAll(raw(superMinerMultiBreak()));

        assertEquals(8, grim.flagsOf("MultiBreak").size(), "one per shared tick");
        assertEquals(8, grim.flags().size(), "and nothing else at all");
    }

    /** One break a tick, the same blocks, flags nothing even with experimental checks on. */
    @Test
    void spreading_the_same_breaks_one_per_tick_trips_nothing_at_all() {
        GrimBreakingChecks grim = seededNamed().withExperimentalChecks();
        List<GrimDig> spread = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            spread.add(GrimDig.start(i * 2L, MULTI_NAMED + i));
            spread.add(GrimDig.start(i * 2L + 1, MULTI_CROSS + i).withFace(GrimDig.NORTH));
        }
        grim.acceptAll(spread);
        assertEquals(List.of(), grim.flags().stream().map(Object::toString).toList());
    }

    // --- the break gate, one window at a time --------------------------------

    /**
     * The gate's answer for one client tick, as {@code MinerStateMachine.driveBreakGate}
     * computes it.
     *
     * @param namedQueued     {@code PositionBreaker.offer} took the tick
     * @param vanillaEligible everything but the arbiter says vanilla may hold the attack key
     */
    /**
     * @param namedQueued     the break gate queued a named break this tick
     * @param namedFires      ...and the aim gates in {@code drain()} let it through. A queued
     *                        break that is REFUSED writes no packet, which is the case the
     *                        model used to conflate with a fired one.
     * @param vanillaEligible everything except the arbitration says vanilla may hold the key
     */
    private record GateTick(boolean namedQueued, boolean namedFires, boolean vanillaEligible) {}

    private static GateTick namedTick() {
        return new GateTick(true, true, true);
    }

    /**
     * The tick the census is full of: the sweep named a block, and the aim gates then refused
     * it because the head was still crossing to it. 8674 of 12933 queued breaks in the
     * measured session were this tick.
     */
    private static GateTick refusedTick() {
        return new GateTick(true, false, true);
    }

    /** The sweep's chosen target went out of reach; the crosshair still has a block. */
    private static GateTick vanillaTick() {
        return new GateTick(false, false, true);
    }

    /**
     * A sweep naming three blocks, losing its target for two ticks, naming one more, losing
     * it again, and naming a last one. Every named-to-vanilla transition in it is a pair the
     * new packet placement drops into a single movement window.
     */
    private static final List<GateTick> SWEEP_LOSING_ITS_TARGET = List.of(
        namedTick(), namedTick(), namedTick(), vanillaTick(),
        vanillaTick(), namedTick(), vanillaTick(), namedTick());

    /**
     * The dig stream the break gate writes, in wire order, keyed by MOVEMENT WINDOW.
     *
     * <p>The window {@code MultiBreak} counts inside is delimited by the FLYING packet, not by
     * the client tick — {@code GrimBreakingChecks.rollTick} is what clears
     * {@code mbHasBroken}, and it runs on one. Since the named dig moved to
     * {@code SendMovementPacketsEvent.Post} the two breakers sit either side of it:
     *
     * <pre>
     *   TickEvent.Pre / handleKeybinds   vanilla dig for tick N   -- window N-1
     *   LocalPlayer.tick                 &gt;&gt;&gt; FLYING PACKET N
     *   SendMovementPacketsEvent.Post    named dig for tick N     -- window N
     * </pre>
     *
     * <p>So window N holds {@code named(N)} and {@code vanilla(N+1)}, and an arbiter that only
     * ever compares the two breakers WITHIN a tick cannot see that pair at all.
     *
     * <p>A queued named break is NOT taken to fire. The aim gates in {@code drain()} refuse
     * two thirds of them, and a refused one costs the whole tick: it wrote no packet, and the
     * gate had already released vanilla's key on the strength of the queue. Safety is not the
     * only thing this stream answers for — {@link #a_refused_named_break_leaves_vanilla_the_tick}
     * reads it for throughput.
     *
     * @param latched whether the gate consults {@code BreakerArbiterPolicy.vanillaMayBreak},
     *                i.e. whether {@code PositionBreaker}'s read-and-clear fire latch is
     *                folded in. False reproduces the gate as the reorder left it.
     */
    private static List<GrimDig> gateStream(List<GateTick> ticks, boolean latched) {
        List<GrimDig> stream = new ArrayList<>();
        boolean namedFired = false;                    // PositionBreaker's latch
        for (int tick = 0; tick < ticks.size(); tick++) {
            GateTick t = ticks.get(tick);
            boolean firedLastTick = namedFired;        // ...read and cleared by the gate
            namedFired = false;
            boolean vanillaWouldBreak = latched
                ? BreakerArbiterPolicy.vanillaMayBreak(t.vanillaEligible(), firedLastTick)
                : t.vanillaEligible();
            // Two emitters, not two branches. The key decision and the drain are separate
            // code paths a tick apart in the real gate, and modelling them as an if/else was
            // what hid the refused-break case: it made a queued break that never fired look
            // as though it had taken the tick from vanilla and spent it.
            if (BreakerArbiterPolicy.vanillaKeyDown(vanillaWouldBreak)) {
                stream.add(GrimDig.start(tick - 1, GATE_VANILLA + tick)
                    .withFace(GrimDig.NORTH));
            }
            if (t.namedQueued() && t.namedFires()) {
                stream.add(GrimDig.start(tick, GATE_NAMED + tick));
                namedFired = true;
            }
        }
        return stream;
    }

    private static GrimBreakingChecks seededGate() {
        GrimBreakingChecks grim = seeded().withExperimentalChecks();
        for (int i = 0; i < 24; i++) {
            grim.with(GATE_NAMED + i, GrimStateType.STONE);
            grim.with(GATE_VANILLA + i, GrimStateType.STONE);
        }
        return grim;
    }

    private static List<String> gateFlags(List<GateTick> ticks, boolean latched) {
        GrimBreakingChecks grim = seededGate();
        grim.acceptAll(gateStream(ticks, latched));
        return grim.flags().stream().map(Object::toString).toList();
    }

    /**
     * The pair the per-tick arbiter cannot see: a named break and the NEXT tick's vanilla
     * break, in one window.
     *
     * <p>Two named-to-vanilla transitions in the sweep, two {@code MultiBreak}s. This is the
     * shape the removed {@code multi-break} setting used to make opt-in and default-off, and
     * the reorder reintroduced it by moving one of the two digs across the flying packet.
     */
    @Test
    void a_named_break_and_the_next_ticks_vanilla_break_share_one_window() {
        GrimBreakingChecks grim = seededGate();
        grim.acceptAll(gateStream(SWEEP_LOSING_ITS_TARGET, false));

        assertEquals(4, grim.flagsOf("MultiBreak").size(),
            "one per named fire whose following tick vanilla is eligible for");
    }

    /**
     * ...and the constraint the gate has to keep: never two block-breaks inside one movement
     * window. A named break must therefore stand vanilla down for the tick AFTER it fired,
     * because that is the tick whose vanilla dig lands in the window the named one is in.
     */
    @Test
    void the_break_gate_never_puts_two_breakers_in_one_window() {
        assertEquals(List.of(), gateFlags(SWEEP_LOSING_ITS_TARGET, true),
            "the window is closed by the flying packet, not by the client tick");
    }

    /**
     * And what the latch does NOT cost: the ceiling. Two named breaks in consecutive ticks are
     * separated by a flying packet, so they are already in different windows and the latch has
     * no reason to withhold the second. Naming every tick still fills every window.
     */
    @Test
    void naming_every_tick_still_reaches_one_break_per_window() {
        List<GateTick> everyTick = new ArrayList<>();
        for (int i = 0; i < 20; i++) everyTick.add(namedTick());

        // Twenty named breaks and the one vanilla break that fits in the window ahead of the
        // first of them: twenty-one windows, one break in each. The latch withholds nothing
        // from the named path — that was the ceiling worth protecting — and it is now the
        // ONLY thing standing between the two breakers, the arbiter having been the wrong
        // shape for a window the flying packet closes.
        assertEquals(21, gateStream(everyTick, true).size(), "one break per window");
        assertEquals(List.of(), gateFlags(everyTick, true));
        assertFalse(gateFlags(everyTick, false).isEmpty(),
            "and without the latch this same stream is the unsafe one");
    }

    /**
     * The regression the whole census is about, in one stream.
     *
     * <p>Every tick the sweep names a block and the aim gates refuse it — the ordinary case
     * while the head is still crossing to that block, and 8674 of 12933 queued breaks in the
     * measured session. Vanilla has a wanted block under the crosshair throughout.
     *
     * <p>The gate used to break NOTHING here. It released the attack key because a named
     * break was QUEUED, and the queue is decided before the flying packet while the refusal
     * comes after it — so the tick was taken from vanilla and then spent by nobody. Measured:
     * {@code vsd 11.5} stand-downs a second against {@code pb .../4.6} fires, near seven dead
     * mining ticks a second, on a mine whose own computed ceiling was 11.3 BPS.
     *
     * <p>Nothing in this stream is unsafe: every break is vanilla's, one per window.
     */
    @Test
    void a_refused_named_break_leaves_vanilla_the_tick() {
        List<GateTick> refusedThroughout = new ArrayList<>();
        for (int i = 0; i < 8; i++) refusedThroughout.add(refusedTick());

        assertEquals(8, gateStream(refusedThroughout, true).size(),
            "a break the aim gates refuse must not cost vanilla its tick");
        assertEquals(List.of(), gateFlags(refusedThroughout, true));
    }
}
