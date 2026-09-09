package ru.smole.addon.feature.foraging;

import java.util.List;

import ru.smole.addon.feature.foraging.TreeComponents.Tree;

/**
 * Which tree a floating label stands at. Kind first, distance second: a birch grove puts
 * four labels within a few blocks of each other, and a {@code MUSHROOM TREE} label has been
 * seen standing between a mushroom stem and a dark oak. Distance alone misfiles both; a
 * label may only ever claim a tree of the kind it names.
 *
 * <p>Vertically the label sits anywhere from mid-trunk to a few blocks over the crown, so
 * the window runs from just under the lowest log to {@link #ABOVE_SLACK} over the highest.
 */
public final class HologramTreeMatch {

    public record Sighting(TreeKind kind, int percent, double x, double y, double z) {}

    public static final double BELOW_SLACK = 1.0;
    public static final double ABOVE_SLACK = 4.0;

    private HologramTreeMatch() {}

    /** The tree this label belongs to, or null. {@code radius} is horizontal, to the nearest log. */
    public static Tree match(Sighting sighting, List<Tree> trees, double radius) {
        if (sighting.kind() == null) return null;
        double radiusSq = radius * radius;

        Tree best = null;
        double bestSq = Double.MAX_VALUE;
        for (Tree tree : trees) {
            if (tree.kind() != sighting.kind()) continue;
            if (sighting.y() < tree.minY() - BELOW_SLACK) continue;
            if (sighting.y() > tree.maxY() + 1 + ABOVE_SLACK) continue;

            double d = tree.nearestHorizontalDistSq(sighting.x(), sighting.z());
            if (d > radiusSq || d >= bestSq) continue;
            best = tree;
            bestSq = d;
        }
        return best;
    }
}
