package ru.smole.addon.feature.foraging;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ru.smole.addon.util.TextUtil;

/**
 * Reads the label a regenerating tree wears — {@code DARK OAK TREE 80% regenerated}. The
 * marker pattern is what makes a line a label at all and yields the percent; the kind
 * pattern names the tree. Both are settings, because the wording is the server's.
 */
public final class TreeLabelParser {

    public static final String DEFAULT_MARKER_REGEX = "(?i)(\\d{1,3})\\s*%\\s*regenerated";
    public static final String DEFAULT_KIND_REGEX = "(?i)\\b(dark\\s+oak|oak|birch|mushroom)\\s+tree\\b";

    /** {@code kind} is null when the marker matched but no kind word did. */
    public record Label(TreeKind kind, int percent) {}

    private final Pattern marker;
    private final Pattern kind;

    public TreeLabelParser(String markerRegex, String kindRegex) {
        this.marker = Pattern.compile(markerRegex);
        this.kind = Pattern.compile(kindRegex);
    }

    /** The label in this text, or null when it carries no marker. */
    public Label parse(String text) {
        if (text == null || text.isEmpty()) return null;
        String plain = TextUtil.uncolored(text);

        Matcher m = marker.matcher(plain);
        if (!m.find()) return null;
        int percent = m.groupCount() >= 1 && m.group(1) != null ? clamp(m.group(1)) : -1;

        Matcher k = kind.matcher(plain);
        TreeKind found = k.find() && k.groupCount() >= 1 ? TreeKind.ofWord(k.group(1)) : null;
        return new Label(found, percent);
    }

    static int clamp(String digits) {
        try {
            return Math.max(0, Math.min(100, Integer.parseInt(digits)));
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
