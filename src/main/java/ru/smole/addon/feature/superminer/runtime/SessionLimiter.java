package ru.smole.addon.feature.superminer.runtime;

import ru.smole.addon.feature.superminer.CommandSequence;
import ru.smole.addon.feature.superminer.SessionLimitPolicy;

/**
 * The session budget and how a session ends.
 *
 * <p>Owns {@link SessionLimitPolicy} (how much working time is left) and, once the limit
 * has fired, a {@link CommandSequence} (which command is due). Everything that touches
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

    private final MinerSettings cfg;

    private final SessionLimitPolicy budget = new SessionLimitPolicy();
    private CommandSequence sequence;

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

    /**
     * Hand the budget back by hand.
     *
     * <p>The only door out of the accumulate-across-toggles rule that
     * {@link SessionLimitPolicy} exists to enforce, which is why it is a button in the
     * module's GUI and not something an ordinary toggle can reach: stopping and starting
     * still must not buy a fresh session, but the operator who knows the last three hours
     * were a reconnect loop rather than mining should not have to wait them out.
     *
     * <p>Cancels a shutdown already under way as well. Pressed while the end-of-session
     * commands are being typed, the question being answered is "should this session
     * stop?", and the answer is no; leaving {@code spent} set would otherwise forfeit the
     * fresh budget at the very next deactivation.
     */
    public void resetBudget(long nowMs) {
        sequence = null;
        spent = false;
        budget.reset(nowMs);
    }

    public Status tick(long nowMs) {
        if (sequence == null) {
            long limitMs = (long) (cfg.sessionLimitHours.get() * MS_PER_HOUR);
            if (!budget.expired(nowMs, limitMs)) return Status.RUNNING;
            spent = true;
            sequence = new CommandSequence(cfg.sessionEndCommands.get(), nowMs, CMD_GAP_MS);
            // Falls through, so an empty command list finishes in this same tick.
        }

        // Snapshotted so the re-check below reads the reference this call started with,
        // not whatever onDeactivate() may have just replaced it with.
        CommandSequence seq = sequence;
        String line = seq.next(nowMs);
        if (line != null) {
            CommandSink.send(line, "session-end command");
            // CommandSink.send can re-enter onDeactivate() synchronously: a configured
            // line like ".toggle super-miner" reaches Meteor's ToggleCommand, which calls
            // Module.toggle() -> SuperMiner.onDeactivate() -> this class's own
            // onDeactivate(), clearing `sequence`, before send() returns. If that
            // happened the module already stood itself down; report RUNNING rather than
            // dereferencing a sequence that is gone (same fix, same reason, as
            // FailsafeCommandRunner.tick).
            if (sequence == null) return Status.RUNNING;
        }
        return seq.done() ? Status.FINISHED : Status.SHUTTING_DOWN;
    }
}
