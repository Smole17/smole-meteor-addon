package ru.smole.addon.protocol;

import meteordevelopment.meteorclient.MeteorClient;
import meteordevelopment.meteorclient.events.game.GameJoinedEvent;
import meteordevelopment.meteorclient.events.game.GameLeftEvent;
import meteordevelopment.meteorclient.events.packets.PacketEvent;
import meteordevelopment.meteorclient.events.world.BlockUpdateEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.orbit.EventHandler;
import meteordevelopment.orbit.EventPriority;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.mixin.IClientLevelAccessor;

import java.util.EnumMap;
import java.util.Map;

/**
 * Wires {@link BreakPacketGuard} into the one place every module's digging
 * packets pass through: {@code Connection.send}.
 *
 * <p>Installed once from {@link SmoleAddon#onInitialize()} and never toggled —
 * it is not a module because a module the user forgets to enable is a module
 * that does not stop the flag, and because every drop it makes is a packet the
 * server would have discarded anyway (see {@link BreakPacketGuard} for why that
 * bar is non-negotiable).
 *
 * <p><b>The prediction flag.</b> {@code MultiPlayerGameMode.startPrediction}
 * opens {@code BlockStatePredictionHandler.startPredicting()}, runs the destroy,
 * and sends the packet the action returns — all inside the try-with-resources,
 * so {@code isPredicting()} is still true when this handler runs. That single
 * bit separates vanilla's own break flow (which has already emptied the position
 * client-side, legitimately) from a module writing a raw packet at a position it
 * never touched.
 */
public final class DigPacketFilter {

    private static final DigPacketFilter INSTANCE = new DigPacketFilter();

    /** Log a line every time a drop reason crosses another multiple of this. */
    private static final int LOG_EVERY = 100;

    private final BreakPacketGuard guard = new BreakPacketGuard();
    private final Map<BreakPacketGuard.Verdict, Integer> drops = new EnumMap<>(BreakPacketGuard.Verdict.class);

    /**
     * Grim's FastBreak, run against the stream that actually leaves this client. Fed here
     * rather than from any one module because the check has a single break context and
     * every module's packets share it — which is the whole reason it fires. See
     * {@link FastBreakWatch}.
     */
    private final FastBreakWatch fastBreak = new FastBreakWatch();

    /** The position of the last START that went out, for the swing half of FastBreak. */
    private BlockPos fastBreakTarget;

    private long tick;

    private DigPacketFilter() {}

    /** Subscribe the filter to the Meteor bus. Call once, from addon init. */
    public static void install() {
        MeteorClient.EVENT_BUS.subscribe(INSTANCE);
    }

    /** How many packets each reason has dropped this session. */
    public static Map<BreakPacketGuard.Verdict, Integer> drops() {
        return INSTANCE.drops;
    }

    /** What Grim's FastBreak would be reading off this client right now. */
    public static FastBreakWatch fastBreak() {
        return INSTANCE.fastBreak;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event) {
        tick++;
    }

    @EventHandler
    private void onGameJoined(GameJoinedEvent event) {
        guard.reset();
        fastBreak.reset();
        fastBreakTarget = null;
    }

    @EventHandler
    private void onGameLeft(GameLeftEvent event) {
        guard.reset();
        fastBreak.reset();
        fastBreakTarget = null;
    }

    /**
     * A block came back at a position — the memory of having broken it is void.
     * Posted from {@code LevelChunk.setBlockState} on the main thread, which
     * covers server block updates and the client's own predictions alike; the
     * guard ignores the air ones.
     */
    @EventHandler
    private void onBlockUpdate(BlockUpdateEvent event) {
        guard.observeBlockUpdate(event.pos.asLong(), event.newState.isAir());
    }

    /**
     * Runs at {@link EventPriority#LOWEST} so every module that wants to inspect
     * or rewrite the packet has had its turn first: what this sees is what would
     * have gone out.
     */
    @EventHandler(priority = EventPriority.LOWEST)
    private void onSend(PacketEvent.Send event) {
        if (event.packet instanceof ServerboundPunchPacket) {
            observeSwing();
            return;
        }
        if (!(event.packet instanceof ServerboundPlayerActionPacket packet)) return;

        DigAction action = switch (packet.getAction()) {
            case START_DESTROY_BLOCK -> DigAction.START;
            case ABORT_DESTROY_BLOCK -> DigAction.CANCEL;
            case STOP_DESTROY_BLOCK -> DigAction.FINISH;
            default -> null;
        };
        if (action == null) return;

        Minecraft mc = Minecraft.getInstance();
        // Every client-originated digging packet is written on the render thread;
        // anything else would be reading the world and the guard's maps off it.
        if (mc.level == null || mc.player == null || !mc.isSameThread()) return;

        BlockPos pos = packet.getPos();
        guard.holdingPiercingWeapon(mc.player.getMainHandItem().has(DataComponents.PIERCING_WEAPON));
        BreakPacketGuard.Verdict verdict = guard.inspect(
            tick, action, pos.asLong(), facts(mc, pos),
            ((IClientLevelAccessor) mc.level).invokeGetBlockStatePredictionHandler().isPredicting());

        if (!verdict.dropped()) {
            observe(mc, action, pos);
            return;
        }

        event.cancel();
        count(mc, verdict, action, pos);
    }

    /**
     * Feed the mirror — after the guard, so it sees exactly the stream the server does.
     *
     * <p>{@code getDestroyProgress} is the client's own answer to the question Grim asks
     * {@code BlockBreakSpeed.getBlockDamage}: how much of this block one tick takes off,
     * penalty for being off the ground included.
     */
    private void observe(Minecraft mc, DigAction action, BlockPos pos) {
        switch (action) {
            case START -> {
                fastBreakTarget = pos;
                fastBreak.start(System.currentTimeMillis(), damageAt(mc, pos));
            }
            case FINISH -> fastBreak.finish(System.currentTimeMillis());
            case CANCEL -> { }
        }
    }

    /** Grim re-reads the block's speed off every animation packet and keeps the maximum. */
    private void observeSwing() {
        if (fastBreakTarget == null) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || !mc.isSameThread()) return;
        fastBreak.swing(damageAt(mc, fastBreakTarget));
    }

    private static double damageAt(Minecraft mc, BlockPos pos) {
        BlockState state = mc.level.getBlockState(pos);
        if (state.isAir()) return 1.0;   // Grim exempts the start entirely; 1.0 is one tick
        return state.getDestroyProgress(mc.player, mc.player.level(), pos);
    }

    private static DigBlock facts(Minecraft mc, BlockPos pos) {
        BlockState state = mc.level.getBlockState(pos);
        if (state.isAir()) return DigBlock.AIR;

        boolean noHitbox = state.is(Blocks.BUBBLE_COLUMN)
            || state.is(Blocks.MOVING_PISTON)
            || (state.is(Blocks.LIGHT) && !holdingLight(mc));

        return new DigBlock(false, state.liquid(), noHitbox,
            state.getDestroySpeed(mc.level, pos) == -1.0F);
    }

    private static boolean holdingLight(Minecraft mc) {
        return mc.player.getMainHandItem().is(Items.LIGHT) || mc.player.getOffhandItem().is(Items.LIGHT);
    }

    /**
     * Counts the drop, and says so in the log the first time each reason appears
     * and every {@value #LOG_EVERY} after.
     *
     * <p>The held item is in the line because one of the reasons can stop mining
     * outright: Grim rejects every dig packet sent with a piercing weapon in hand,
     * so an item that carries that component — a spear, or anything a server has
     * stapled it onto — turns into "the pickaxe does nothing" with no other
     * symptom. This line is how that gets diagnosed instead of guessed at.
     */
    private void count(Minecraft mc, BreakPacketGuard.Verdict verdict, DigAction action, BlockPos pos) {
        int n = drops.merge(verdict, 1, Integer::sum);
        if (n % LOG_EVERY == 1) {
            SmoleAddon.LOG.info("[dig-guard] dropped {} ({}) at {} holding {} — {} so far",
                action, verdict.label(), pos, mc.player.getMainHandItem().getItem(), n);
        }
    }
}
