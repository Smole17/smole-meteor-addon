package ru.smole.addon.feature.superminer.runtime;

import meteordevelopment.meteorclient.events.render.Render3DEvent;
import meteordevelopment.meteorclient.renderer.ShapeMode;
import meteordevelopment.meteorclient.utils.render.color.SettingColor;
import net.minecraft.util.math.BlockPos;

import java.util.List;

/**
 * What the miner draws in the world.
 *
 * <p>Pure output — it reads state and emits boxes, and nothing here can change a
 * decision. What gets drawn is still a setting; the palette is not.
 */
public final class MinerRenderer {

    private static final SettingColor BLOCK_SIDE_COLOR = new SettingColor(0, 255, 0, 50);
    private static final SettingColor BLOCK_LINE_COLOR = new SettingColor(0, 255, 0, 255);
    private static final SettingColor AREA_SIDE_COLOR = new SettingColor(255, 255, 0, 20);
    private static final SettingColor AREA_LINE_COLOR = new SettingColor(255, 255, 0, 100);
    private static final SettingColor TARGET_SIDE_COLOR = new SettingColor(255, 0, 0, 80);
    private static final SettingColor TARGET_LINE_COLOR = new SettingColor(255, 0, 0, 255);
    private static final SettingColor NEXT_SIDE_COLOR = new SettingColor(0, 150, 255, 60);
    private static final SettingColor NEXT_LINE_COLOR = new SettingColor(0, 150, 255, 255);
    private static final SettingColor PATH_COLOR = new SettingColor(0, 150, 255, 200);

    private final MinerSettings cfg;
    private final MiningArea area;
    private final BlockScanner scanner;
    private final PathPilot path;

    public MinerRenderer(MinerSettings cfg, MiningArea area, BlockScanner scanner, PathPilot path) {
        this.cfg = cfg;
        this.area = area;
        this.scanner = scanner;
        this.path = path;
    }

    public void render(Render3DEvent event, BlockPos targetBlock, BlockPos nextTarget) {

        if (!cfg.render.get()) return;

        // Current target
        if (cfg.renderCurrentTarget.get() && targetBlock != null) {
            event.renderer.box(targetBlock, TARGET_SIDE_COLOR, TARGET_LINE_COLOR, cfg.shapeMode.get(), 0);
        }

        // Next target
        if (cfg.renderNextTarget.get() && nextTarget != null && !nextTarget.equals(targetBlock)) {
            event.renderer.box(nextTarget, NEXT_SIDE_COLOR, NEXT_LINE_COLOR, cfg.shapeMode.get(), 0);
            if (targetBlock != null) {
                event.renderer.line(
                    targetBlock.getX() + 0.5, targetBlock.getY() + 0.5, targetBlock.getZ() + 0.5,
                    nextTarget.getX() + 0.5, nextTarget.getY() + 0.5, nextTarget.getZ() + 0.5,
                    NEXT_LINE_COLOR
                );
            }
        }

        // All blocks to mine
        if (cfg.renderBlocksToMine.get()) {
            SettingColor fadedSide = new SettingColor(BLOCK_SIDE_COLOR.r, BLOCK_SIDE_COLOR.g, BLOCK_SIDE_COLOR.b, 40);
            SettingColor fadedLine = new SettingColor(BLOCK_LINE_COLOR.r, BLOCK_LINE_COLOR.g, BLOCK_LINE_COLOR.b, 150);
            for (BlockPos pos : scanner.blocks) {
                if (pos.equals(targetBlock) || pos.equals(nextTarget)) continue;
                event.renderer.box(pos, fadedSide, fadedLine, cfg.shapeMode.get(), 0);
            }
        }

        // Mining area
        if (cfg.useArea.get() && cfg.renderArea.get()) {
            int minX = Math.min(cfg.pos1.get().getX(), cfg.pos2.get().getX());
            int minY = Math.min(cfg.pos1.get().getY(), cfg.pos2.get().getY());
            int minZ = Math.min(cfg.pos1.get().getZ(), cfg.pos2.get().getZ());
            int maxX = Math.max(cfg.pos1.get().getX(), cfg.pos2.get().getX()) + 1;
            int maxY = Math.max(cfg.pos1.get().getY(), cfg.pos2.get().getY()) + 1;
            int maxZ = Math.max(cfg.pos1.get().getZ(), cfg.pos2.get().getZ()) + 1;

            event.renderer.box(minX, minY, minZ, maxX, maxY, maxZ,
                AREA_SIDE_COLOR, AREA_LINE_COLOR, cfg.shapeMode.get(), 0);

            if (cfg.layerMining.get()) {
                int[] layerBounds = area.currentLayerBounds();
                if (layerBounds != null) {
                    SettingColor layerSide = new SettingColor(0, 255, 0, 30);
                    SettingColor layerLine = new SettingColor(0, 255, 0, 150);
                    event.renderer.box(minX, layerBounds[0], minZ, maxX, layerBounds[1] + 1, maxZ,
                        layerSide, layerLine, ShapeMode.Both, 0);
                }
            }
        }

        // Pathfinder path
        if (cfg.usePathfinder.get() && cfg.renderPath.get() && path.pathExecutor != null && path.pathExecutor.isActive()) {
            List<BlockPos> pathToRender = path.pathExecutor.getRemainingPath();
            if (pathToRender != null && !pathToRender.isEmpty()) {
                SettingColor pathSide = new SettingColor(PATH_COLOR.r, PATH_COLOR.g, PATH_COLOR.b, 30);
                for (int i = 0; i < pathToRender.size(); i++) {
                    BlockPos pos = pathToRender.get(i);
                    double renderY = pos.getY();

                    event.renderer.box(
                        pos.getX() + 0.25, renderY, pos.getZ() + 0.25,
                        pos.getX() + 0.75, renderY + 0.05, pos.getZ() + 0.75,
                        pathSide, PATH_COLOR, ShapeMode.Both, 0
                    );

                    if (i < pathToRender.size() - 1) {
                        BlockPos next = pathToRender.get(i + 1);
                        event.renderer.line(
                            pos.getX() + 0.5, renderY + 0.05, pos.getZ() + 0.5,
                            next.getX() + 0.5, next.getY() + 0.05, next.getZ() + 0.5,
                            PATH_COLOR
                        );
                    }
                }
            }
        }
    }
}
