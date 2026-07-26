package ru.smole.addon.feature.superminer.webhook;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * The compiled form of the {@code chat-keywords} setting: every entry is a regular
 * expression, found anywhere in a chat line, case-insensitively.
 *
 * <p>Compilation happens when the list changes rather than per chat line — chat is
 * spammy, and a {@code Pattern.compile} per entry per line is work this feature does not
 * need to do. {@link #updatedFor(List)} is the whole cache: it hands back the same
 * instance until the operator actually edits the setting.
 *
 * <p><b>Known limitation.</b> A pathological pattern — {@code (a+)+$} and relatives —
 * can stall the calling thread through catastrophic backtracking. The pattern is the
 * operator's own, written in their own client — but the line it runs against is not:
 * {@code SuperMiner.onReceiveMessage} hands it whatever {@code Text} the server sent,
 * and a server can send a multi-KB message. A merely careless pattern plus a hostile
 * server is a client-thread freeze the operator did not choose. There is no guard for
 * it here; if one is ever needed, the cheap fix is a length cap on the string handed
 * to {@link #matches(String)}, not an interruptible matcher.
 */
public final class ChatKeywords {

    /** A dedicated logger rather than {@code SmoleAddon.LOG}: that field shares a class
     *  with {@code CATEGORY}, whose initialiser needs a bootstrapped Minecraft registry,
     *  so touching it from a unit test would fail on class initialisation. */
    private static final Logger LOG = LogManager.getLogger(ChatKeywords.class);

    /** Servers do not agree on case, and chat is routinely Cyrillic — which the
     *  ASCII-only {@code CASE_INSENSITIVE} would not fold on its own. */
    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    public static final ChatKeywords NONE = new ChatKeywords(List.of(), List.of());

    private final List<String> sources;
    private final List<Pattern> patterns;

    private ChatKeywords(List<String> sources, List<Pattern> patterns) {
        this.sources = sources;
        this.patterns = patterns;
    }

    /**
     * @param sources raw setting entries; blank ones are skipped, because an empty
     *                pattern finds itself in every line and would alert on all chat
     */
    public static ChatKeywords of(List<String> sources) {
        if (sources == null || sources.isEmpty()) return NONE;

        List<Pattern> compiled = new ArrayList<>(sources.size());
        for (String source : sources) {
            if (source == null || source.isBlank()) continue;
            compiled.add(compile(source));
        }
        // An unmodifiable copy, not List.copyOf: the setting's list may hold nulls,
        // which List.copyOf rejects.
        List<String> ownSources = Collections.unmodifiableList(new ArrayList<>(sources));
        return new ChatKeywords(ownSources, Collections.unmodifiableList(compiled));
    }

    /**
     * @return {@code this} when {@code sources} still describes this instance, so the
     *         common case — an unchanged list, once per received chat line — costs one
     *         list comparison over short strings and no allocation
     */
    public ChatKeywords updatedFor(List<String> sources) {
        if (this.sources.equals(sources)) return this;
        return of(sources);
    }

    public boolean matches(String line) {
        if (line == null || line.isEmpty()) return false;
        for (Pattern pattern : patterns) {
            if (pattern.matcher(line).find()) return true;
        }
        return false;
    }

    /** An unparseable entry matches literally rather than not at all: a typo must not
     *  silently switch the alert off, which is the one failure this feature cannot have. */
    private static Pattern compile(String source) {
        try {
            Pattern pattern = Pattern.compile(source, FLAGS);
            // A pre-regex literal such as "[VIP]" compiles cleanly as a character
            // class and, under CASE_INSENSITIVE, matches almost any English chat
            // line — worse than noise, because the resulting junk mention can eat
            // the CHAT_MENTION rate-limit window and silence the real one behind it.
            // INFO rather than WARN: this fires on every keystroke while the operator
            // is still typing an entry in the settings GUI (StringListSetting recompiles
            // on each edit), and a compiling-but-syntax-bearing entry is the expected
            // shape of most real entries under this regex-only format, not a defect.
            if (hasRegexSyntax(source)) {
                LOG.info(
                    "SuperMiner webhook: chat keyword \"{}\" contains regex syntax and is read as a regular expression, not literal text",
                    source);
            }
            return pattern;
        } catch (PatternSyntaxException e) {
            LOG.warn(
                "SuperMiner webhook: chat keyword \"{}\" is not a valid regex, matching it literally",
                source, e);
            return Pattern.compile(Pattern.quote(source), FLAGS);
        }
    }

    /**
     * @return whether {@code source} contains a character with special meaning in
     *         {@link java.util.regex.Pattern} syntax — a signal that an entry which
     *         compiles successfully may not mean what a plain keyword would mean.
     *         Package-private so it can be unit-tested directly without capturing
     *         log output.
     */
    static boolean hasRegexSyntax(String source) {
        if (source == null) return false;
        for (int i = 0; i < source.length(); i++) {
            switch (source.charAt(i)) {
                case '[': case ']':
                case '(': case ')':
                case '{': case '}':
                case '?': case '*': case '+':
                case '.':
                case '|':
                case '^': case '$':
                case '\\':
                    return true;
                default:
                    // not regex syntax, keep scanning
            }
        }
        return false;
    }
}
