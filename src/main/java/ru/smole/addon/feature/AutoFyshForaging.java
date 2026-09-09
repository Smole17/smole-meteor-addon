package ru.smole.addon.feature;

import java.util.List;
import java.util.regex.PatternSyntaxException;

import meteordevelopment.meteorclient.events.game.GameJoinedEvent;
import meteordevelopment.meteorclient.events.game.ReceiveMessageEvent;
import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.orbit.EventHandler;
import ru.smole.addon.feature.foraging.ChopStallPolicy;
import ru.smole.addon.feature.foraging.HologramTreeMatch.Sighting;
import ru.smole.addon.feature.foraging.TreeChatParser;
import ru.smole.addon.feature.foraging.TreeKind;
import ru.smole.addon.feature.foraging.TreeLabelParser;
import ru.smole.addon.feature.foraging.runtime.ForagingDiagnostics;
import ru.smole.addon.feature.foraging.runtime.ForagingRenderer;
import ru.smole.addon.feature.foraging.runtime.ForagingSettings;
import ru.smole.addon.feature.foraging.runtime.ForagingToolSwapper;
import ru.smole.addon.feature.foraging.runtime.TreeBook;
import ru.smole.addon.feature.foraging.runtime.TreeHologramScanner;
import ru.smole.addon.feature.superminer.MineMode;
import ru.smole.addon.feature.superminer.MinerState;
import ru.smole.addon.feature.superminer.WalkFutilityPolicy;
import ru.smole.addon.feature.superminer.runtime.MinerSettings;

/**
 * SuperMiner pointed at Fysh's trees. Everything that walks, aims, holds the attack and
 * watches for staff is the miner's; what this class adds is the three rules the miner has
 * no words for. A tree wearing a "% regenerated" label is kept out of the scan. A hit is
 * credited by the chat line the server writes, not by the block turning to air. A mushroom
 * tree takes the Mushroom Axe and nothing else does.
 *
 * <p>The seam is {@link #afterScan()}: between the miner's scan and its state machine, the
 * book rebuilds its trees, reads the labels, picks the tree to work and hands the scanner
 * the gate. By the time the machine runs, the only logs it can see belong to that tree.
 */
public class AutoFyshForaging extends SuperMiner {

    /** How often the labels are read and the book refreshed. Between refreshes the gate stands. */
    private static final int HOLOGRAM_SCAN_PERIOD_TICKS = 5;
    /** Labels are read this much further than the scan, so a tree at the edge is still judged. */
    private static final double LABEL_SCAN_MARGIN = 8.0;

    final ForagingSettings fcfg = new ForagingSettings(settings);
    private final TreeHologramScanner holograms = new TreeHologramScanner();
    private final ForagingToolSwapper axes = new ForagingToolSwapper(fcfg);
    private final TreeBook book = new TreeBook(new TreeBook.Config() {
        @Override public long nowMs() { return SuperMiner.nowMs(); }
        @Override public double hologramRadius() { return fcfg.hologramRadius.get(); }
        @Override public long memoryMs() { return fcfg.treeMemorySeconds.get() * 1000L; }
        @Override public long stallExcludeMs() { return fcfg.stallExcludeSeconds.get() * 1000L; }
        @Override public double labelScanRadius() { return cfg.searchRange.get() + LABEL_SCAN_MARGIN; }
        @Override public boolean kindEnabled(TreeKind kind) { return fcfg.kindEnabled(kind); }
        @Override public boolean toolFor(TreeKind kind) { return axes.hasToolFor(kind); }
    });
    private final ChopStallPolicy stall = new ChopStallPolicy();
    private final ForagingDiagnostics fdiag = new ForagingDiagnostics();
    private final ForagingRenderer frenderer = new ForagingRenderer();

    private List<Sighting> sightings = List.of();
    private int holoTicks = 0;

    private TreeLabelParser labelParser;
    private String labelParserKey;
    private TreeChatParser chatParser;
    private String chatParserKey;

    public AutoFyshForaging() {
        super("auto-fysh-foraging",
            "Chops Fysh's trees the way Super Miner mines: walks to a tree, holds the axe on a log until chat credits the hit, "
                + "skips trees whose hologram says they are regenerating, and takes the Mushroom Axe to mushroom trees.");
        scanner.setGate(book::gate);
    }

    @Override
    protected MinerSettings.Profile profile() {
        return MinerSettings.Profile.FORAGER;
    }

    @Override
    protected boolean breakByAir() {
        return false;
    }

    @Override
    protected int stuckBreakTicks() {
        return fcfg.hitTimeoutTicks.get();
    }

    @Override
    protected int dryBreakTicks() {
        // Past the forager's own approach clock, so a tree the pathfinder cannot reach is
        // stalled and re-chosen by the book before the miner's escape ever engages.
        return Math.max(WalkFutilityPolicy.DRY_TICKS, fcfg.approachTimeoutSeconds.get() * 20 + 100);
    }

    @Override
    public void onActivate() {
        // Hidden under the FORAGER profile, but every miner path reads the live value.
        cfg.mineMode.set(MineMode.Hold);
        super.onActivate();
        if (!isActive()) return;   // the mutual-exclusion check toggled us back off
        book.reset();
        stall.release();
        sightings = List.of();
        holoTicks = 0;
        fdiag.reset();
        fdiag.logConfig(fcfg);
    }

    @Override
    public void onDeactivate() {
        super.onDeactivate();
        book.reset();
        stall.release();
    }

    @Override
    protected void afterScan() {
        long now = nowMs();

        if (++holoTicks >= HOLOGRAM_SCAN_PERIOD_TICKS) {
            holoTicks = 0;
            TreeLabelParser parser = labelParser();
            sightings = parser == null ? List.of() : holograms.scan(cfg.searchRange.get() + LABEL_SCAN_MARGIN, parser);

            TreeBook.Refresh refresh = book.refresh(scanner.blocks, sightings);
            if (refresh.commitChanged()) {
                if (book.committedId() == TreeBook.NONE) stall.release();
                else stall.commit(now);
                selector.clearWalkTargetCache();
            }
            if (refresh.gateChanged()) {
                scanner.blocks.removeIf(p -> !book.gate(p.asLong()));
                scanner.blockSet.removeIf(p -> !book.gate(p.asLong()));
                selector.clearWalkTargetCache();
                fdiag.gateChanges++;
            }
        }

        boolean chopping = book.committedId() != TreeBook.NONE && minerState() == MinerState.MINING;
        if (chopping) stall.chopping(now);
        switch (stall.verdict(now, chopping,
                fcfg.chopStallSeconds.get() * 1000L, fcfg.approachTimeoutSeconds.get() * 1000L)) {
            case CHOP_STALL -> {
                fdiag.chopStalls++;
                book.markStalled();
                stall.release();
            }
            case APPROACH_TIMEOUT -> {
                fdiag.approachTimeouts++;
                book.markStalled();
                stall.release();
            }
            case NONE -> { }
        }

        axes.tick(book.committedKind());
        fdiag.tick(now, cfg.diagnostics.get(), book, holograms, axes);
    }

    /**
     * Runs beside the miner's own chat handler, not instead of it: orbit registers both.
     * A progress line for the committed tree's kind is a hit; 100% or the reward line is
     * the tree paying out.
     */
    @EventHandler
    private void onForagingChat(ReceiveMessageEvent event) {
        if (!isActive() || mc.player == null) return;
        TreeChatParser parser = chatParser();
        if (parser == null) return;

        String line = event.getMessage().getString();
        long now = nowMs();

        TreeChatParser.Progress progress = parser.progress(line);
        if (progress != null) {
            if (book.creditProgress(progress.kind(), progress.percent())) {
                fdiag.progressCredited++;
                stall.progress(now);
                recordBreak(aimedBlock(), false);
                if (progress.percent() >= 100) {
                    fdiag.rewards++;
                    book.markDone();
                }
            } else {
                fdiag.progressOrphan++;
            }
            return;
        }

        if (parser.reward(line)) {
            fdiag.rewards++;
            book.markDone();
        }
    }

    @EventHandler
    private void onForagingRender(Render3DEvent event) {
        if (cfg.render.get() && fcfg.renderTrees.get()) frenderer.render(event, book, cfg.shapeMode.get());
    }

    /** The book's records are positions in a world; a new world gets an empty book. */
    @EventHandler
    private void onForagingGameJoined(GameJoinedEvent event) {
        book.reset();
        stall.release();
        sightings = List.of();
    }

    @Override
    public String getInfoString() {
        String state = switch (minerState()) {
            case IDLE -> "Idle";
            case MINING -> "Chop";
            case WALKING -> "Walk";
            case RETURNING -> "Return";
        };
        TreeBook.Record c = book.committed();
        String tree = c == null ? ""
            : " " + c.tree.kind().label() + (c.lastPercent >= 0 ? " " + c.lastPercent + "%" : "");
        return state + tree + " [" + book.eligible + "/" + book.known + "]";
    }

    private TreeLabelParser labelParser() {
        String key = fcfg.hologramRegex.get() + " " + fcfg.kindRegex.get();
        if (!key.equals(labelParserKey)) {
            labelParserKey = key;
            try {
                labelParser = new TreeLabelParser(fcfg.hologramRegex.get(), fcfg.kindRegex.get());
            } catch (PatternSyntaxException e) {
                labelParser = null;
                warning("Foraging: hologram-regex or kind-regex does not compile - " + e.getDescription());
            }
        }
        return labelParser;
    }

    private TreeChatParser chatParser() {
        String key = fcfg.progressRegex.get() + " " + fcfg.rewardRegex.get();
        if (!key.equals(chatParserKey)) {
            chatParserKey = key;
            try {
                chatParser = new TreeChatParser(fcfg.progressRegex.get(), fcfg.rewardRegex.get());
            } catch (PatternSyntaxException e) {
                chatParser = null;
                warning("Foraging: progress-regex or reward-regex does not compile - " + e.getDescription());
            }
        }
        return chatParser;
    }
}
