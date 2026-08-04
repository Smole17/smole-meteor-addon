package ru.smole.addon.bot;

/**
 * Turns whatever the operator pasted into the {@code channel-id} setting into a channel
 * snowflake.
 *
 * <p>Copying a channel id out of Discord gives a bare number, but the two things sitting
 * right next to that menu item — "Copy Link" and typing {@code #channel} into a message —
 * give {@code https://discord.com/channels/<guild>/<channel>} and {@code <#channel>}
 * instead. Both look like an id to a person and neither is one, and the failure they
 * produce is an HTTP 404 on a background worker: nothing arrives, and nothing says why.
 * Accepting all three costs one scan and removes the likeliest first-run mistake.
 *
 * <p>The channel is the <em>last</em> snowflake in every accepted form, which is what
 * makes one rule cover all of them: in a channel link the guild id comes first.
 */
public final class ChannelId {

    private ChannelId() {}

    /** Discord snowflakes are 17-20 digits today. Accepting 15 leaves room to spare
     *  while still rejecting the stray small numbers a URL fragment can contain. */
    private static final int MIN_DIGITS = 15;

    /** @return the channel snowflake, or "" if there is none to be found. */
    public static String parse(String raw) {
        if (raw == null) return "";

        String found = "";
        int runStart = -1;
        for (int i = 0; i <= raw.length(); i++) {
            boolean digit = i < raw.length() && raw.charAt(i) >= '0' && raw.charAt(i) <= '9';
            if (digit) {
                if (runStart < 0) runStart = i;
                continue;
            }
            if (runStart >= 0) {
                if (i - runStart >= MIN_DIGITS) found = raw.substring(runStart, i);
                runStart = -1;
            }
        }
        return found;
    }
}
