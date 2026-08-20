package ru.smole.addon.feature.superminer.failsafe;

/**
 * What tripped, and how urgent it is relative to the others.
 *
 * <p>Priority is an ordering, not a severity: <em>lower wins</em>, matching both
 * reference macros. It exists because one staff check produces several symptoms at
 * once — a forced rotation is usually accompanied by a teleport, and a world change
 * by both — and the arbiter must react to the cause rather than to whichever packet
 * happened to arrive first.
 */
public enum FailsafeType {

    /** The world went away under us: a warp, a dimension change, a server move.
     *  Ranked first because every other symptom is downstream of it. */
    WORLD_CHANGE(2, "world change"),

    /** The server opened a container on us — a captcha, a check panel, a verify
     *  menu. Ranked just below a world change because it has no benign reading:
     *  the client's own screens send no such packet, so somebody did this. */
    SERVER_SCREEN(3, "server screen"),

    /** Mining Fatigue is on us. Ranked here for the same reason as the screen above
     *  — in a mine of one-hit blocks nothing applies it by accident — and above the
     *  rotation because it is aimed at the mining itself rather than at the player:
     *  it invalidates every break time the module has computed, so continuing is not
     *  merely suspicious, it is provably wrong to the server. */
    MINING_FATIGUE(4, "mining fatigue"),

    /** The server pointed our head somewhere we did not. The classic staff probe:
     *  a bot snaps straight back, a human takes 200-400 ms and lands elsewhere. */
    FORCED_ROTATION(5, "forced rotation"),

    /** The server moved us. Ranked below rotation because a forced rotation is the
     *  more specific signal when both fire together. */
    TELEPORT(6, "teleport"),

    /** Another player has been standing on top of us. */
    PLAYER_NEARBY(7, "player nearby"),

    /** Somebody said our name, or matched a keyword we armed. Ranked last on
     *  purpose: it is the loosest signal in the layer, and a staff member who both
     *  wrote to us and turned our head has told us something more specific than the
     *  message did. */
    CHAT_MENTION(8, "chat mention");

    private final int priority;
    private final String label;

    FailsafeType(int priority, String label) {
        this.priority = priority;
        this.label = label;
    }

    /** Lower wins. */
    public int priority() {
        return priority;
    }

    /** Human-readable, for the chat alert and the Discord notification. */
    public String label() {
        return label;
    }
}
