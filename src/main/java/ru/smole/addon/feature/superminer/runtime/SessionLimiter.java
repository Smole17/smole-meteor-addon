package ru.smole.addon.feature.superminer.runtime;

import meteordevelopment.meteorclient.commands.Commands;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import net.minecraft.client.MinecraftClient;
import ru.smole.addon.feature.superminer.SessionEndSequence;
import ru.smole.addon.feature.superminer.SessionLimitPolicy;

/**
 * The session budget and how a session ends.
 *
 * <p>Owns {@link SessionLimitPolicy} (how much working time is left) and, once the limit
 * has fired, a {@link SessionEndSequence} (which command is due). Everything that touches
 * the client is here; both collaborators are pure and unit-tested.
 */
public final class SessionLimiter {

    /** What the caller must do about this tick. */
    public enum Status {
        /** Carry on mining. */
        RUNNING,
        /** Stand down and return; the shutdown is under way. */
        SHUTTING_DOWN,
        /** Stand down and switch the module off. */
        FINISHED
    }

    /** Time between two end-of-session commands. A constant rather than a setting, in
     *  the spirit of the 2026-08-03 settings collapse: two or three lines a second apart
     *  is ordinary typing, and nothing here needs tuning per server. */
    private static final long CMD_GAP_MS = 1000L;

    private static final double MS_PER_HOUR = 3_600_000.0;

    private final MinecraftClient mc = MinecraftClient.getInstance();
    private final MinerSettings cfg;

    private final SessionLimitPolicy budget = new SessionLimitPolicy();
    private SessionEndSequence sequence;

    /** The limit has fired this session, so the budget is forfeit at the next stop.
     *  Deliberately not zeroed at detection: the shutdown's own SESSION_END alert reports
     *  the elapsed time, and a budget zeroed a second earlier would report 0.0/3.0 h for
     *  a session that had just run its full length. */
    private boolean spent;

    public SessionLimiter(MinerSettings cfg) {
        this.cfg = cfg;
    }

    public void onActivate(long nowMs) {
        sequence = null;
        budget.onActivate(nowMs);
    }

    public void onDeactivate(long nowMs) {
        sequence = null;
        budget.onDeactivate(nowMs);
        // Also on the paths that never reached FINISHED — a kick or a manual toggle in
        // the middle of the shutdown. Without this the next activation would fire the
        // limit again within a tick.
        if (spent) {
            budget.reset(nowMs);
            spent = false;
        }
    }

    public long elapsedMs(long nowMs) {
        return budget.elapsedMs(nowMs);
    }

    public Status tick(long nowMs) {
        if (sequence == null) {
            long limitMs = (long) (cfg.sessionLimitHours.get() * MS_PER_HOUR);
            if (!budget.expired(nowMs, limitMs)) return Status.RUNNING;
            spent = true;
            sequence = new SessionEndSequence(cfg.sessionEndCommands.get(), nowMs, CMD_GAP_MS);
            // Falls through, so an empty command list finishes in this same tick.
        }

        String line = sequence.next(nowMs);
        if (line != null) send(line);
        return sequence.done() ? Status.FINISHED : Status.SHUTTING_DOWN;
    }

    /** Sends a configured line the way the client would if it were typed by hand. */
    private void send(String line) {
        // Both sinks below need a network handler; Commands.dispatch reads the command
        // source off it. Without one the sequence still advances and the module still
        // switches off — there is simply nobody to say it to.
        if (mc.player == null || mc.getNetworkHandler() == null) return;

        if (line.startsWith(".")) {
            try {
                Commands.dispatch(line.substring(1));
            } catch (Exception e) {
                // Broader than the declared CommandSyntaxException on purpose: a Meteor
                // command can also throw while executing, and nothing a user types into
                // this list may take down the tick.
                ChatUtils.warning("SuperMiner: session-end command failed: " + line);
            }
            return;
        }
        // Routes a leading / to sendChatCommand and everything else to sendChatMessage —
        // the same split the client makes when you type it yourself.
        ChatUtils.sendPlayerMsg(line);
    }
}
