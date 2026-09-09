package ru.smole.addon.feature.foraging.runtime;

import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import ru.smole.addon.feature.foraging.TreeAvailabilityPolicy.State;

/** The committed tree's box in green, every regenerating, paid-out or stalled tree's in grey. */
public final class ForagingRenderer {

    private static final SettingColor COMMITTED_SIDE = new SettingColor(0, 255, 0, 25);
    private static final SettingColor COMMITTED_LINE = new SettingColor(0, 255, 0, 200);
    private static final SettingColor BLOCKED_SIDE = new SettingColor(160, 160, 160, 15);
    private static final SettingColor BLOCKED_LINE = new SettingColor(160, 160, 160, 120);

    public void render(Render3DEvent event, TreeBook book, ShapeMode shape) {
        long committed = book.committedId();
        for (TreeBook.Record r : book.records()) {
            boolean isCommitted = r.id == committed;
            if (!isCommitted && r.state == State.AVAILABLE) continue;
            event.renderer.box(
                r.tree.minX(), r.tree.minY(), r.tree.minZ(),
                r.tree.maxX() + 1, r.tree.maxY() + 1, r.tree.maxZ() + 1,
                isCommitted ? COMMITTED_SIDE : BLOCKED_SIDE,
                isCommitted ? COMMITTED_LINE : BLOCKED_LINE,
                shape, 0);
        }
    }
}
