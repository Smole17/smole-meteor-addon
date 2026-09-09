package ru.smole.addon.feature.foraging;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ru.smole.addon.util.TextUtil;

/**
 * Reads the two chat lines a tree produces: {@code Dark Oak Tree progress: 45%} per hit
 * and {@code TREE REWARD! Oak Wood x617} at the end. The trailing {@code (3)} the server
 * appends at 100% is simply not part of either pattern.
 */
public final class TreeChatParser {

    public static final String DEFAULT_PROGRESS_REGEX =
        "(?i)\\b([a-z]+(?:\\s+[a-z]+)?)\\s+tree\\s+progress:\\s*(\\d{1,3})\\s*%";
    public static final String DEFAULT_REWARD_REGEX = "(?i)tree\\s+reward!";

    /** {@code kind} is null when the line is a progress line for a kind we do not know. */
    public record Progress(TreeKind kind, int percent) {}

    private final Pattern progress;
    private final Pattern reward;

    public TreeChatParser(String progressRegex, String rewardRegex) {
        this.progress = Pattern.compile(progressRegex);
        this.reward = Pattern.compile(rewardRegex);
    }

    public Progress progress(String line) {
        if (line == null || line.isEmpty()) return null;
        Matcher m = progress.matcher(TextUtil.uncolored(line));
        if (!m.find() || m.groupCount() < 2) return null;
        return new Progress(TreeKind.ofWord(m.group(1)), TreeLabelParser.clamp(m.group(2)));
    }

    public boolean reward(String line) {
        if (line == null || line.isEmpty()) return false;
        return reward.matcher(TextUtil.uncolored(line)).find();
    }
}
