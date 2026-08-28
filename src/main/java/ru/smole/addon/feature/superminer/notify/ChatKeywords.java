package ru.smole.addon.feature.superminer.notify;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

public final class ChatKeywords {

    private static final Logger LOG = LogManager.getLogger(ChatKeywords.class);

    private static final int FLAGS = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;

    public static final ChatKeywords NONE = new ChatKeywords(List.of(), List.of());

    private final List<String> sources;
    private final List<Pattern> patterns;

    private ChatKeywords(List<String> sources, List<Pattern> patterns) {
        this.sources = sources;
        this.patterns = patterns;
    }

    public static ChatKeywords of(List<String> sources) {
        if (sources == null || sources.isEmpty()) return NONE;

        List<Pattern> compiled = new ArrayList<>(sources.size());
        for (String source : sources) {
            if (source == null || source.isBlank()) continue;
            compiled.add(compile(source));
        }
        List<String> ownSources = Collections.unmodifiableList(new ArrayList<>(sources));
        return new ChatKeywords(ownSources, Collections.unmodifiableList(compiled));
    }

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

    private static Pattern compile(String source) {
        try {
            Pattern pattern = Pattern.compile(source, FLAGS);
            if (hasRegexSyntax(source)) {
                LOG.info(
                    "SuperMiner notify: chat keyword \"{}\" contains regex syntax and is read as a regular expression, not literal text",
                    source);
            }
            return pattern;
        } catch (PatternSyntaxException e) {
            LOG.warn(
                "SuperMiner notify: chat keyword \"{}\" is not a valid regex, matching it literally",
                source, e);
            return Pattern.compile(Pattern.quote(source), FLAGS);
        }
    }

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
            }
        }
        return false;
    }
}
