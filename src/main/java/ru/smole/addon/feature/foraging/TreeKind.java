package ru.smole.addon.feature.foraging;

import java.util.List;
import java.util.Locale;

/**
 * The four trees Fysh grows, each with the block ids that make up its trunk, the words a
 * hologram or chat line calls it, and whether it is the kind the Mushroom Axe is for.
 *
 * <p>Stripped logs and mushroom caps are deliberately absent: the server's trees are logs
 * and stems, and a stripped log in the forest is decoration.
 */
public enum TreeKind {
    OAK("oak", "Oak", false, "minecraft:oak_log", "minecraft:oak_wood"),
    BIRCH("birch", "Birch", false, "minecraft:birch_log", "minecraft:birch_wood"),
    DARK_OAK("dark oak", "Dark Oak", false, "minecraft:dark_oak_log", "minecraft:dark_oak_wood"),
    MUSHROOM("mushroom", "Mushroom", true, "minecraft:mushroom_stem");

    private final String word;
    private final String label;
    private final boolean mushroom;
    private final List<String> blockIds;

    TreeKind(String word, String label, boolean mushroom, String... blockIds) {
        this.word = word;
        this.label = label;
        this.mushroom = mushroom;
        this.blockIds = List.of(blockIds);
    }

    /** The lower-case words a label or chat line uses: "dark oak", "birch". */
    public String word() {
        return word;
    }

    /** The capitalised words for the info string and the log: "Dark Oak". */
    public String label() {
        return label;
    }

    public boolean mushroom() {
        return mushroom;
    }

    public List<String> blockIds() {
        return blockIds;
    }

    /** The kind whose trunk this block id belongs to, or null. */
    public static TreeKind ofBlockId(String blockId) {
        if (blockId == null) return null;
        for (TreeKind kind : values()) {
            if (kind.blockIds.contains(blockId)) return kind;
        }
        return null;
    }

    /** The kind these words name, ignoring case and runs of whitespace, or null. */
    public static TreeKind ofWord(String words) {
        if (words == null) return null;
        String wanted = words.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        for (TreeKind kind : values()) {
            if (kind.word.equals(wanted)) return kind;
        }
        return null;
    }
}
