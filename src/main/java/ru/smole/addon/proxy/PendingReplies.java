package ru.smole.addon.proxy;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.List;

/**
 * Which client has answered which of the server's pings and keep-alives.
 *
 * <p>Both clients receive every one and both answer, but the server wants a single answer
 * per id, so only the active client's first answer is relayed. The rest are remembered:
 * when control moves to a client that answered while inactive, those answers have to reach
 * the server or the account times out on a link that looks silent.
 */
public final class PendingReplies {

    public enum Kind {
        PING,
        KEEP_ALIVE
    }

    public record Reply(Kind kind, long id) {
    }

    /** No honest server outstands this many; the cap is what keeps a rude peer bounded. */
    private static final int MAX_TRACKED = 64;

    private final List<Entry> entries = new ArrayList<>();
    private final EnumSet<ClientId> live = EnumSet.allOf(ClientId.class);

    private static final class Entry {
        final Kind kind;
        final long id;
        final EnumSet<ClientId> answered = EnumSet.noneOf(ClientId.class);
        boolean relayed;

        Entry(Kind kind, long id) {
            this.kind = kind;
            this.id = id;
        }
    }

    public void track(Kind kind, long id) {
        entries.add(new Entry(kind, id));
        while (entries.size() > MAX_TRACKED) entries.remove(0);
    }

    /**
     * Records an answer and reports whether it should be relayed upstream.
     *
     * @return true only for the active client's first answer to a given id
     */
    public boolean onAnswer(Kind kind, long id, ClientId client, boolean fromActive) {
        Entry entry = find(kind, id);
        if (entry == null) return fromActive;

        entry.answered.add(client);
        boolean relay = fromActive && !entry.relayed;
        if (relay) entry.relayed = true;
        if (entry.relayed && entry.answered.containsAll(live)) entries.remove(entry);
        return relay;
    }

    /** The answers this client gave while inactive, in the order the server asked for them. */
    public List<Reply> takeUnrelayedAnswersOf(ClientId newActive) {
        List<Reply> out = new ArrayList<>();
        Iterator<Entry> it = entries.iterator();
        while (it.hasNext()) {
            Entry entry = it.next();
            if (!entry.relayed && entry.answered.contains(newActive)) {
                out.add(new Reply(entry.kind, entry.id));
                it.remove();
            }
        }
        return out;
    }

    /** Forgets a departed client: settled ids are done, unsettled ones wait for the survivor. */
    public void forget(ClientId gone) {
        live.remove(gone);
        Iterator<Entry> it = entries.iterator();
        while (it.hasNext()) {
            Entry entry = it.next();
            entry.answered.remove(gone);
            if (entry.relayed && entry.answered.containsAll(live)) it.remove();
        }
    }

    public int size() {
        return entries.size();
    }

    private Entry find(Kind kind, long id) {
        for (Entry entry : entries) {
            if (entry.kind == kind && entry.id == id) return entry;
        }
        return null;
    }
}
