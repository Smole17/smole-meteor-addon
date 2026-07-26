package ru.smole.addon.bot;

/**
 * Reassembles one logical WebSocket text message from the frames it arrives in.
 *
 * <p>{@link java.net.http.WebSocket.Listener#onText} is documented to deliver a message
 * in parts, with {@code last} true only on the final one. Discord's gateway payloads
 * are routinely large enough to split, and a half-payload is not valid JSON — so
 * handling each call as a whole message fails intermittently and only under load,
 * which is the worst way for it to fail.
 */
public final class FrameAccumulator {

    private final StringBuilder buffer = new StringBuilder();

    /** @return the complete message when {@code last} is true, otherwise null. */
    public String accept(CharSequence data, boolean last) {
        if (data != null) buffer.append(data);
        if (!last) return null;
        String message = buffer.toString();
        buffer.setLength(0);
        return message;
    }

    /** Throw away a partially received message — call when the socket is replaced. */
    public void reset() {
        buffer.setLength(0);
    }
}
