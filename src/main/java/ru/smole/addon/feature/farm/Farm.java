package ru.smole.addon.feature.farm;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.gui.components.BossHealthOverlay;
import net.minecraft.client.gui.components.LerpingBossEvent;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ItemLore;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.event.inventory.InventoryOpenEvent;
import ru.smole.addon.feature.boss.BossText;
import ru.smole.addon.mixin.hud.BossBarHudAccessor;
import ru.smole.addon.util.TextUtil;

/**
 * Reads the FARM mode's crop displays, its upgrades menu and its money panel, and hands the result
 * to {@link FarmHud}, which ranks every purchase by how long it takes to pay for itself.
 *
 * <p>It buys nothing. Both purchases are made by hand; this only says which one is worth making.
 */
public class Farm extends Module {

    private static final long SAVE_INTERVAL_MS = 30_000L;
    private static final long DEBUG_DUMP_INTERVAL_MS = 5_000L;
    private static final int DEBUG_DUMP_LINES = 5;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    private final Setting<Integer> scanInterval = sgGeneral.add(new IntSetting.Builder()
            .name("scan-interval")
            .description("How often to read nearby crop displays, in ticks.")
            .defaultValue(10)
            .min(1)
            .sliderRange(1, 40)
            .build()
    );

    private final Setting<Double> scanRadius = sgGeneral.add(new DoubleSetting.Builder()
            .name("scan-radius")
            .description("Only crop displays within this many blocks are read.")
            .defaultValue(64)
            .min(8)
            .sliderRange(8, 128)
            .build()
    );

    private final Setting<String> menuTitle = sgGeneral.add(new StringSetting.Builder()
            .name("menu-title")
            .description("Inventories whose title contains this are read as the upgrades menu.")
            .defaultValue("Прокачки")
            .build()
    );

    private final Setting<String> serverFilter = sgGeneral.add(new StringSetting.Builder()
            .name("server-filter")
            .description("Only read while the server address or name contains this. Empty means any server.")
            .defaultValue("")
            .build()
    );

    private final Setting<Integer> staleAfter = sgGeneral.add(new IntSetting.Builder()
            .name("stale-after")
            .description("Minutes after which a reading is shown as stale. The crops are scattered, so a row can be much older than the one above it.")
            .defaultValue(10)
            .min(1)
            .sliderRange(1, 120)
            .build()
    );

    private final Setting<Boolean> debug = sgGeneral.add(new BoolSetting.Builder()
            .name("debug")
            .description("Logs unreadable displays and lore, and any crop whose display and menu disagree about income. Use it when the mode rewords something.")
            .defaultValue(false)
            .build()
    );

    private final FarmStore store = new FarmStore();
    private final List<String> lineBuffer = new ArrayList<>();
    private final List<String> menuLineBuffer = new ArrayList<>();

    private int watchedContainerId = -1;
    private int tickCounter;
    private long lastSave;
    private long lastDebugDump;
    private long lastMenuDebugDump;
    private boolean loaded;

    public Farm() {
        super(SmoleAddon.CATEGORY, "farm", "Ranks FARM crop levels and menu upgrades by payback time.");
    }

    public static Farm get() {
        return Modules.get().get(Farm.class);
    }

    public FarmStore store() {
        return store;
    }

    public long staleAfterMs() {
        return staleAfter.get() * 60_000L;
    }

    @Override
    public void onActivate() {
        if (!loaded) {
            FarmStorage.load(store, FarmStorage.defaultFile());
            loaded = true;
        }

        watchedContainerId = -1;
        tickCounter = 0;
    }

    @Override
    public void onDeactivate() {
        if (store.isDirty()) FarmStorage.save(store, FarmStorage.defaultFile());
    }

    /**
     * The event fires from the head of {@code handleOpenScreen}, before the contents packet lands,
     * so it only arms the read — the slots themselves are picked up on the following ticks.
     */
    @EventHandler
    private void onInventoryOpen(InventoryOpenEvent event) {
        if (!serverMatches()) return;

        String title = TextUtil.uncolored(event.getTitle().getString());
        if (!title.contains(menuTitle.get())) return;

        watchedContainerId = event.getSyncId();
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (mc.player == null || mc.level == null || !serverMatches()) return;

        long now = System.currentTimeMillis();

        readMenu(now);
        readBossBar(now);

        if (++tickCounter >= scanInterval.get()) {
            tickCounter = 0;
            scanDisplays(now);
            reportDivergence();
        }

        if (store.isDirty() && now - lastSave >= SAVE_INTERVAL_MS) {
            FarmStorage.save(store, FarmStorage.defaultFile());
            lastSave = now;
        }
    }

    private void scanDisplays(long now) {
        double radius = scanRadius.get();
        double radiusSq = radius * radius;

        int unmatched = 0;
        lineBuffer.clear();

        for (Entity entity : mc.level.entitiesForRendering()) {
            if (!(entity instanceof Display.TextDisplay display)) continue;
            if (entity.distanceToSqr(mc.player) > radiusSq) continue;

            Display.TextDisplay.TextRenderState state = display.textRenderState();
            if (state == null || state.text() == null) continue;

            List<String> lines = clean(state.text().getString().split("\n"));
            if (lines.isEmpty()) continue;

            CropDisplayReading reading = CropDisplayParser.parse(lines, now);
            if (reading != null) {
                store.putDisplay(reading);
                continue;
            }

            // The join is real work, paid per unmatched display, every scan interval — skip it
            // unless debug is on to actually read the sample it builds.
            if (debug.get() && unmatched < DEBUG_DUMP_LINES) lineBuffer.add(String.join(" | ", lines));
            unmatched++;
        }

        if (unmatched > 0) dumpUnmatched(now, unmatched);
    }

    /**
     * Re-read every tick while the menu is open rather than once: the contents arrive after the
     * open packet, and the lore changes again the moment something is bought.
     */
    private void readMenu(long now) {
        if (watchedContainerId < 0) return;

        AbstractContainerMenu menu = mc.player.containerMenu;
        if (menu == null || menu.containerId != watchedContainerId) {
            watchedContainerId = -1;
            return;
        }

        int unmatched = 0;
        menuLineBuffer.clear();

        for (Slot slot : menu.slots) {
            ItemStack stack = slot.getItem();
            if (stack.isEmpty()) continue;

            ItemLore lore = stack.get(DataComponents.LORE);
            if (lore == null || lore.lines().isEmpty()) continue;

            List<String> lines = new ArrayList<>(lore.lines().size());
            for (Component line : lore.lines()) lines.add(BossText.clean(line.getString()));

            String name = BossText.clean(stack.getHoverName().getString());
            CropMenuReading reading = MenuLoreParser.parse(name, lines, now);
            if (reading != null) {
                store.putMenu(reading);
                continue;
            }

            // Most slots in any GUI legitimately are not crop upgrades — buttons, filler glass,
            // decoration — and dumping every one of those would bury the line that actually
            // matters. Only an item whose lore contains a key this parser recognises is counted
            // and, under debug, sampled: that is the "unreadable lore" the debug description
            // promises, not "any item that failed to parse".
            if (!MenuLoreParser.hasRecognisedKey(lines)) continue;

            if (debug.get() && unmatched < DEBUG_DUMP_LINES) {
                menuLineBuffer.add(name + ": " + String.join(" | ", lines));
            }
            unmatched++;
        }

        if (unmatched > 0) dumpUnmatchedMenu(now, unmatched);
    }

    private void readBossBar(long now) {
        if (mc.gui == null || mc.gui.hud == null) return;

        // 26.2 hangs the overlay off Gui.hud, not off Gui itself: Gui has no boss member at all.
        BossHealthOverlay overlay = mc.gui.hud.getBossOverlay();
        if (!(overlay instanceof BossBarHudAccessor accessor)) return;

        List<String> lines = new ArrayList<>();
        for (LerpingBossEvent bar : accessor.getBossBars().values()) {
            if (bar == null || bar.getName() == null) continue;
            lines.add(BossText.clean(bar.getName().getString()));
        }

        if (lines.isEmpty()) return;

        AccountReading reading = BalanceParser.parse(lines, now);
        if (reading != null) store.putAccount(reading);
    }

    /**
     * A level's gain comes off the display and a tier's out of the menu, so the two are only
     * comparable while both count income the same way. This is the alarm for when they stop.
     */
    private void reportDivergence() {
        if (!debug.get()) return;

        for (String crop : store.incomeDivergence()) {
            SmoleAddon.LOG.info("[Farm] {}: display and menu disagree about income", crop);
        }
    }

    private void dumpUnmatched(long now, int count) {
        if (!debug.get() || now - lastDebugDump < DEBUG_DUMP_INTERVAL_MS) return;

        lastDebugDump = now;
        SmoleAddon.LOG.info("[Farm] {} nearby displays did not parse as crops, sample:", count);

        for (String sample : lineBuffer) SmoleAddon.LOG.info("[Farm]   \"{}\"", sample);
    }

    /**
     * The menu side of the same log {@link #dumpUnmatched} gives the displays. Without it a
     * rewording of a lore key refuses every reading correctly and quietly — {@code debug}'s own
     * description promises this log, and a player who turns it on to diagnose a dead menu and
     * sees only display dumps has no way to tell the menu is the half that broke.
     */
    private void dumpUnmatchedMenu(long now, int count) {
        if (!debug.get() || now - lastMenuDebugDump < DEBUG_DUMP_INTERVAL_MS) return;

        lastMenuDebugDump = now;
        SmoleAddon.LOG.info("[Farm] {} menu items looked like a crop upgrade but did not parse, sample:", count);

        for (String sample : menuLineBuffer) SmoleAddon.LOG.info("[Farm]   \"{}\"", sample);
    }

    private static List<String> clean(String[] raw) {
        List<String> lines = new ArrayList<>(raw.length);
        for (String line : raw) lines.add(BossText.clean(line));

        return lines;
    }

    private boolean serverMatches() {
        String filter = serverFilter.get().trim().toLowerCase(Locale.ROOT);
        if (filter.isEmpty()) return true;

        ServerData server = mc.getCurrentServer();
        if (server == null) return false;

        String address = server.ip == null ? "" : server.ip.toLowerCase(Locale.ROOT);
        String name = server.name == null ? "" : server.name.toLowerCase(Locale.ROOT);

        return address.contains(filter) || name.contains(filter);
    }
}
