package ru.smole.addon.feature.superminer.runtime;

import ru.smole.addon.feature.superminer.CommandSequence;
import ru.smole.addon.feature.superminer.SessionLimitPolicy;

public final class SessionLimiter {

    public enum Status {
        RUNNING,
        SHUTTING_DOWN,
        FINISHED
    }

    private static final long CMD_GAP_MS = 1000L;

    private static final double MS_PER_HOUR = 3_600_000.0;

    private final MinerSettings cfg;

    private final SessionLimitPolicy budget = new SessionLimitPolicy();
    private CommandSequence sequence;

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
        if (spent) {
            budget.reset(nowMs);
            spent = false;
        }
    }

    public long elapsedMs(long nowMs) {
        return budget.elapsedMs(nowMs);
    }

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
        }

        CommandSequence seq = sequence;
        String line = seq.next(nowMs);
        if (line != null) {
            CommandSink.send(line, "session-end command");
            if (sequence == null) return Status.RUNNING;
        }
        return seq.done() ? Status.FINISHED : Status.SHUTTING_DOWN;
    }
}
