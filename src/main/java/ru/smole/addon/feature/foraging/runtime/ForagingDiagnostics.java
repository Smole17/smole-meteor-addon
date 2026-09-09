package ru.smole.addon.feature.foraging.runtime;

import java.util.Locale;

import ru.smole.addon.SmoleAddon;
import ru.smole.addon.feature.foraging.TreeKind;

/**
 * The line the tuning pass reads. Every five seconds while diagnostics are on: what the
 * book knows, what is committed and how it is going, what the labels did, what the hotbar
 * did, and how the chat lines were spent. The miner's own [AF diag] line keeps printing
 * beside it with hits per second in the BPS slot.
 */
public final class ForagingDiagnostics {

    private static final long PERIOD_MS = 5_000L;

    public int progressCredited, progressOrphan, rewards, chopStalls, approachTimeouts, gateChanges;
    private long lastLogMs = Long.MIN_VALUE;
    private long lastSwaps = 0;

    public void reset() {
        progressCredited = progressOrphan = rewards = chopStalls = approachTimeouts = gateChanges = 0;
        lastLogMs = Long.MIN_VALUE;
        lastSwaps = 0;
    }

    public void logConfig(ForagingSettings f) {
        SmoleAddon.LOG.info(String.format(Locale.ROOT,
            "[AF foraging cfg] kinds oak %s birch %s darkOak %s mushroom %s | mushroomAxe '%s' axe '%s' | "
                + "holoRadius %.1f memory %ds hitTimeout %dt chopStall %ds approach %ds stallExclude %ds | "
                + "holo /%s/ kind /%s/ progress /%s/ reward /%s/ | renderTrees %s",
            f.chopOak.get(), f.chopBirch.get(), f.chopDarkOak.get(), f.chopMushroom.get(),
            f.mushroomAxeName.get(), f.axeName.get(),
            f.hologramRadius.get(), f.treeMemorySeconds.get(), f.hitTimeoutTicks.get(),
            f.chopStallSeconds.get(), f.approachTimeoutSeconds.get(), f.stallExcludeSeconds.get(),
            f.hologramRegex.get(), f.kindRegex.get(), f.progressRegex.get(), f.rewardRegex.get(),
            f.renderTrees.get()));
    }

    public void tick(long nowMs, boolean enabled, TreeBook book, TreeHologramScanner holograms,
                     ForagingToolSwapper tools) {
        if (!enabled) return;
        if (lastLogMs != Long.MIN_VALUE && nowMs - lastLogMs < PERIOD_MS) return;
        lastLogMs = nowMs;

        TreeBook.Record c = book.committed();
        String commit = c == null ? "none"
            : String.format(Locale.ROOT, "%s@%d,%d,%d %s hits %d prog %d%% %s",
                kindWord(c.tree.kind()), c.tree.minX(), c.tree.minY(), c.tree.minZ(),
                c.state, c.hits, c.lastPercent, c.eligible ? "eligible" : "held");

        StringBuilder sb = new StringBuilder(256);
        sb.append(String.format(Locale.ROOT,
            "[AF trees] known %d elig %d regen %d done %d stalled %d | commit %s | "
                + "holo seen %d matched %d unmatched %d noKind %d | lines credited %d orphan %d reward %d | "
                + "stalls chop %d approach %d | tool '%s' swaps %d | gate changes %d",
            book.known, book.eligible, book.regenerating, book.done, book.stalled, commit,
            holograms.seen, book.matched, book.unmatched, holograms.noKind,
            progressCredited, progressOrphan, rewards,
            chopStalls, approachTimeouts, tools.heldName(), tools.swaps - lastSwaps, gateChanges));
        if (!book.unmatchedSamples.isEmpty()) sb.append(" | unmatched: ").append(book.unmatchedSamples);
        if (!holograms.noKindSamples.isEmpty()) sb.append(" | noKind: ").append(holograms.noKindSamples);
        SmoleAddon.LOG.info(sb.toString());

        lastSwaps = tools.swaps;
        progressCredited = progressOrphan = rewards = chopStalls = approachTimeouts = gateChanges = 0;
    }

    private static String kindWord(TreeKind kind) {
        return kind == null ? "?" : kind.name().toLowerCase(Locale.ROOT);
    }
}
