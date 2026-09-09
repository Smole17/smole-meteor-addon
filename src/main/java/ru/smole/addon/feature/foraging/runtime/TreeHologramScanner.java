package ru.smole.addon.feature.foraging.runtime;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import ru.smole.addon.feature.foraging.HologramTreeMatch.Sighting;
import ru.smole.addon.feature.foraging.TreeLabelParser;

/**
 * Reads every floating label in reach and keeps the ones that say a tree is regenerating.
 * A label is a text display's text or any other entity's custom name — the same two shapes
 * BossTimer and WormAura read — and one text display may carry several lines.
 */
public final class TreeHologramScanner {

    private static final int SAMPLE_LIMIT = 4;

    private final Minecraft mc = Minecraft.getInstance();

    /** Lines that carried the marker, on the last scan. */
    public int seen;
    /** Of those, lines whose kind could not be read. */
    public int noKind;
    public final List<String> noKindSamples = new ArrayList<>();

    public List<Sighting> scan(double radius, TreeLabelParser parser) {
        List<Sighting> out = new ArrayList<>();
        seen = 0;
        noKind = 0;
        noKindSamples.clear();
        if (mc.player == null || mc.level == null) return out;

        double radiusSq = radius * radius;
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity == mc.player) continue;
            if (entity.distanceToSqr(mc.player) > radiusSq) continue;

            String text = labelText(entity);
            if (text == null || text.isEmpty()) continue;

            for (String line : text.split("\n")) {
                TreeLabelParser.Label label = parser.parse(line);
                if (label == null) continue;
                seen++;
                if (label.kind() == null) {
                    noKind++;
                    if (noKindSamples.size() < SAMPLE_LIMIT) noKindSamples.add(line);
                    continue;
                }
                out.add(new Sighting(label.kind(), label.percent(), entity.getX(), entity.getY(), entity.getZ()));
            }
        }
        return out;
    }

    static String labelText(Entity entity) {
        if (entity instanceof Display.TextDisplay display) {
            Display.TextDisplay.TextRenderState state = display.textRenderState();
            return state == null || state.text() == null ? null : state.text().getString();
        }
        if (!entity.hasCustomName()) return null;
        Component name = entity.getCustomName();
        return name == null ? null : name.getString();
    }
}
