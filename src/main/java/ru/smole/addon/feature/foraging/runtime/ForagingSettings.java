package ru.smole.addon.feature.foraging.runtime;

import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.Settings;
import meteordevelopment.meteorclient.settings.StringSetting;
import ru.smole.addon.feature.foraging.TreeChatParser;
import ru.smole.addon.feature.foraging.TreeKind;
import ru.smole.addon.feature.foraging.TreeLabelParser;

/**
 * The Foraging group. Every pattern is a setting for the same reason the failsafe keywords
 * are: the wording is the server's, and it changes without a rebuild.
 */
public final class ForagingSettings {

    public final Setting<Boolean> chopOak;
    public final Setting<Boolean> chopBirch;
    public final Setting<Boolean> chopDarkOak;
    public final Setting<Boolean> chopMushroom;
    public final Setting<String> mushroomAxeName;
    public final Setting<String> axeName;
    public final Setting<String> hologramRegex;
    public final Setting<String> kindRegex;
    public final Setting<String> progressRegex;
    public final Setting<String> rewardRegex;
    public final Setting<Double> hologramRadius;
    public final Setting<Integer> treeMemorySeconds;
    public final Setting<Integer> hitTimeoutTicks;
    public final Setting<Integer> chopStallSeconds;
    public final Setting<Integer> approachTimeoutSeconds;
    public final Setting<Integer> stallExcludeSeconds;
    public final Setting<Boolean> renderTrees;

    public ForagingSettings(Settings settings) {
        SettingGroup sg = settings.createGroup("Foraging");

        chopOak = sg.add(new BoolSetting.Builder()
            .name("chop-oak")
            .description("Work oak trees (oak_log / oak_wood).")
            .defaultValue(true)
            .build());
        chopBirch = sg.add(new BoolSetting.Builder()
            .name("chop-birch")
            .description("Work birch trees (birch_log / birch_wood).")
            .defaultValue(true)
            .build());
        chopDarkOak = sg.add(new BoolSetting.Builder()
            .name("chop-dark-oak")
            .description("Work dark oak trees (dark_oak_log / dark_oak_wood).")
            .defaultValue(true)
            .build());
        chopMushroom = sg.add(new BoolSetting.Builder()
            .name("chop-mushroom")
            .description("Work mushroom trees (mushroom_stem). Needs the Mushroom Axe on the hotbar; without it mushroom trees are simply not eligible.")
            .defaultValue(true)
            .build());
        mushroomAxeName = sg.add(new StringSetting.Builder()
            .name("mushroom-axe-name")
            .description("Item name of the axe that harvests mushroom stems, and ONLY mushroom stems. Matched as a substring, colours ignored. It is held for mushroom trees and never for the other kinds.")
            .defaultValue("Mushroom Axe")
            .build());
        axeName = sg.add(new StringSetting.Builder()
            .name("axe-name")
            .description("Word that marks an ordinary axe on the hotbar, matched as a whole word so a pickaxe does not count. Among the matches the fastest against the tree's log is held; a tie keeps the slot already held.")
            .defaultValue("Axe")
            .build());
        hologramRegex = sg.add(new StringSetting.Builder()
            .name("hologram-regex")
            .description("Java regex that marks a floating label as a regenerating tree; group 1 is the percent. Applied to every text display and named armor stand within search-range + 8.")
            .defaultValue(TreeLabelParser.DEFAULT_MARKER_REGEX)
            .build());
        kindRegex = sg.add(new StringSetting.Builder()
            .name("kind-regex")
            .description("Java regex that names the tree kind on a label; group 1 must be one of: dark oak, oak, birch, mushroom. Try 'dark oak' before 'oak'.")
            .defaultValue(TreeLabelParser.DEFAULT_KIND_REGEX)
            .build());
        progressRegex = sg.add(new StringSetting.Builder()
            .name("progress-regex")
            .description("Java regex for the per-hit chat line; group 1 the kind, group 2 the percent. Each match on the committed tree's kind is one credited hit.")
            .defaultValue(TreeChatParser.DEFAULT_PROGRESS_REGEX)
            .build());
        rewardRegex = sg.add(new StringSetting.Builder()
            .name("reward-regex")
            .description("Java regex for the chat line that pays the tree out. Marks the committed tree done.")
            .defaultValue(TreeChatParser.DEFAULT_REWARD_REGEX)
            .build());
        hologramRadius = sg.add(new DoubleSetting.Builder()
            .name("hologram-radius")
            .description("How far, horizontally, a label may stand from the nearest log of a tree of its kind and still belong to it. Too small and a regenerating tree looks ready; too large and a ready tree inherits a neighbour's label. Unmatched labels are counted in [AF trees] and dumped to the log.")
            .defaultValue(6.0)
            .min(1.0)
            .max(16.0)
            .sliderRange(1.0, 12.0)
            .build());
        treeMemorySeconds = sg.add(new IntSetting.Builder()
            .name("tree-memory-seconds")
            .description("How long a tree stays blocked after it paid out, or after its label was last seen while out of label range. A label is an entity and unloads with distance; without this memory a tree walked away from would look ready again at once.")
            .defaultValue(240)
            .min(10)
            .max(1800)
            .sliderRange(30, 600)
            .build());
        hitTimeoutTicks = sg.add(new IntSetting.Builder()
            .name("hit-timeout-ticks")
            .description("Ticks a log may sit under the held attack with no credit before it is excluded as stuck, and the floor of the aim-stall watch (SuperMiner's per-block watches, with the mine's 20 replaced). When the client finishes its own grind the watch resets on every swing regardless of chat, so this only ever fires when the client cannot finish a grind — a server that cancels the dig and credits on its own clock. Nobody has measured a Fysh hit yet; this is the first number the log will move.")
            .defaultValue(60)
            .min(20)
            .max(400)
            .sliderRange(20, 200)
            .build());
        chopStallSeconds = sg.add(new IntSetting.Builder()
            .name("chop-stall-seconds")
            .description("Seconds of chopping the committed tree with no progress line before it is marked stalled — the server refusing it, a protected log, the wrong tool.")
            .defaultValue(15)
            .min(3)
            .max(120)
            .sliderRange(5, 60)
            .build());
        approachTimeoutSeconds = sg.add(new IntSetting.Builder()
            .name("approach-timeout-seconds")
            .description("Seconds committed to a tree without ever chopping it before it is marked stalled — the pathfinder cannot get there.")
            .defaultValue(45)
            .min(5)
            .max(300)
            .sliderRange(10, 120)
            .build());
        stallExcludeSeconds = sg.add(new IntSetting.Builder()
            .name("stall-exclude-seconds")
            .description("How long a stalled tree stays out of the running.")
            .defaultValue(120)
            .min(10)
            .max(1800)
            .sliderRange(30, 600)
            .build());
        renderTrees = sg.add(new BoolSetting.Builder()
            .name("render-trees")
            .description("Draw the committed tree's box in green and every regenerating or paid-out tree's box in grey.")
            .defaultValue(true)
            .build());

        // Field-initialisation order puts this group after Session; the user looks for it
        // right after General.
        if (settings.groups.remove(sg)) settings.groups.add(Math.min(1, settings.groups.size()), sg);
    }

    public boolean kindEnabled(TreeKind kind) {
        if (kind == null) return false;
        return switch (kind) {
            case OAK -> chopOak.get();
            case BIRCH -> chopBirch.get();
            case DARK_OAK -> chopDarkOak.get();
            case MUSHROOM -> chopMushroom.get();
        };
    }
}
