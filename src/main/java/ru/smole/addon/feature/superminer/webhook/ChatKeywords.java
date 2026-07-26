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
 * can stall the calling thread on a long line through catastrophic backtracking. There
 * is no guard: the pattern is the operator's own, written in their own client.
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
            return Pattern.compile(source, FLAGS);
        } catch (PatternSyntaxException e) {
            LOG.warn(
                "SuperMiner webhook: chat keyword \"{}\" is not a valid regex, matching it literally",
                source, e);
            return Pattern.compile(Pattern.quote(source), FLAGS);
        }
    }
}
