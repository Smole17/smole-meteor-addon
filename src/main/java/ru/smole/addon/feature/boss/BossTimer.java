package ru.smole.addon.feature.boss;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.PatternSyntaxException;

import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.gui.GuiTheme;
import meteordevelopment.meteorclient.gui.widgets.WWidget;
import meteordevelopment.meteorclient.gui.widgets.containers.WTable;
import meteordevelopment.meteorclient.gui.widgets.pressable.WButton;
import meteordevelopment.meteorclient.settings.BoolSetting;
import meteordevelopment.meteorclient.settings.DoubleSetting;
import meteordevelopment.meteorclient.settings.IntSetting;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.settings.StringSetting;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.systems.modules.Modules;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.feature.boss.BossReading;
import ru.smole.addon.feature.boss.BossText;
import ru.smole.addon.feature.boss.HologramLine;

/**
 * Tracks boss respawns on any server whose boss holograms are a bare name over a countdown
 * ("ЛЕШИЙ" over "ВРЕМЯ ДО СПАВНА: 00:08:21"); a boss drops out of the list the moment
 * its countdown runs out, which is also when the server takes the hologram away.
 * {@link BossTimerHud} draws the result, soonest spawn first.
 */
public class BossTimer extends Module {

    private static final long SAVE_INTERVAL_MS = 30_000L;
    private static final long DEBUG_DUMP_INTERVAL_MS = 5_000L;
    private static final int DEBUG_DUMP_LINES = 5;

    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgAlerts = settings.createGroup("Alerts");
    private final SettingGroup sgPatterns = settings.createGroup("Patterns");

    // General

    private final Setting<Integer> scanInterval = sgGeneral.add(new IntSetting.Builder()
            .name("scan-interval")
            .description("How often to read nearby holograms, in ticks.")
            .defaultValue(10)
            .min(1)
            .sliderRange(1, 40)
            .build()
    );

    private final Setting<Double> scanRadius = sgGeneral.add(new DoubleSetting.Builder()
            .name("scan-radius")
            .description("Only holograms within this many blocks are read.")
            .defaultValue(64)
            .min(8)
            .sliderRange(8, 128)
            .build()
    );

    private final Setting<String> serverFilter = sgGeneral.add(new StringSetting.Builder()
            .name("server-filter")
            .description("Only track while the server address or name contains this. Empty (the default) means any server.")
            .defaultValue("")
            .build()
    );

    private final Setting<Integer> keepAfterSpawn = sgGeneral.add(new IntSetting.Builder()
            .name("keep-after-spawn")
            .description("Seconds a boss stays listed after its timer ran out. 0 drops it right away.")
            .defaultValue(0)
            .min(0)
            .sliderRange(0, 300)
            .build()
    );

    private final Setting<Boolean> debug = sgGeneral.add(new BoolSetting.Builder()
            .name("debug")
            .description("Logs every hologram reading to the game log — use it when the patterns stop matching.")
            .defaultValue(false)
            .build()
    );

    // Alerts

    private final Setting<Boolean> chatAlerts = sgAlerts.add(new BoolSetting.Builder()
            .name("chat-alerts")
            .description("Announces an upcoming spawn in chat.")
            .defaultValue(true)
            .build()
    );

    private final Setting<Integer> alertLead = sgAlerts.add(new IntSetting.Builder()
            .name("alert-lead")
            .description("Seconds before the spawn to announce it. 0 announces at the spawn itself.")
            .defaultValue(60)
            .min(0)
            .sliderRange(0, 600)
            .visible(chatAlerts::get)
            .build()
    );

    // Patterns

    private final Setting<String> timePattern = sgPatterns.add(new StringSetting.Builder()
            .name("time-pattern")
            .description("Hologram line holding the countdown. Group 1 is HH:MM:SS or MM:SS.")
            .defaultValue(BossHologramScanner.DEFAULT_TIME_PATTERN)
            .onChanged(value -> rebuildScanner())
            .build()
    );

    private final Setting<String> namePattern = sgPatterns.add(new StringSetting.Builder()
            .name("boss-name-pattern")
            .description("Which lines may be a boss name. Group 1 is the name; the line above a countdown wins.")
            .defaultValue(BossHologramScanner.DEFAULT_NAME_PATTERN)
            .onChanged(value -> rebuildScanner())
            .build()
    );

    private final BossTimerStore store = new BossTimerStore();
    private final List<HologramLine> lineBuffer = new ArrayList<>();

    private BossHologramScanner scanner = new BossHologramScanner();

    private boolean loaded;
    private int ticksSinceScan;
    private long lastSave;
    private long lastDebugDump;

    public BossTimer() {
        super(SmoleAddon.CATEGORY, "boss-timer", "Reads boss respawn timers off server holograms and shows them on the HUD.");
    }

    public static BossTimer get() {
        return Modules.get().get(BossTimer.class);
    }

    public BossTimerStore store() {
        return store;
    }

    @Override
    public void onActivate() {
        rebuildScanner();

        if (!loaded) {
            BossTimerStorage.load(store, BossTimerStorage.defaultFile());
            loaded = true;
        }

        ticksSinceScan = 0;
        lastSave = System.currentTimeMillis();
    }

    @Override
    public void onDeactivate() {
        if (store.isDirty()) BossTimerStorage.save(store, BossTimerStorage.defaultFile());
    }

    @EventHandler
    public void onTick(TickEvent.Post event) {
        long now = System.currentTimeMillis();

        // Flushed before the server check so a disconnect can't strand the last readings.
        flushIfDue(now);

        if (mc.player == null || mc.level == null || !serverMatches()) return;

        if (++ticksSinceScan >= scanInterval.get()) {
            ticksSinceScan = 0;
            scanHolograms(now);
        }

        // Alerts before the prune: with no grace period the spawn is the last moment the entry
        // still exists.
        if (chatAlerts.get()) {
            for (BossTimerStore.Alert alert : store.pollAlerts(now, alertLead.get() * 1000L)) announce(alert);
        }

        store.prune(now, keepAfterSpawn.get() * 1000L);
    }

    private void flushIfDue(long now) {
        if (!store.isDirty() || now - lastSave < SAVE_INTERVAL_MS) return;

        BossTimerStorage.save(store, BossTimerStorage.defaultFile());
        lastSave = now;
    }

    private void scanHolograms(long now) {
        double radius = scanRadius.get();
        double radiusSq = radius * radius;

        lineBuffer.clear();

        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity == mc.player) continue;
            if (entity.distanceToSqr(mc.player) > radiusSq) continue;

            String text = hologramText(entity);
            if (text == null || text.isEmpty()) continue;

            String[] lines = text.split("\n");
            for (int i = 0; i < lines.length; i++) {
                lineBuffer.add(new HologramLine(entity.getId(), i, lines[i], entity.getX(), entity.getY(), entity.getZ()));
            }
        }

        if (lineBuffer.isEmpty()) return;

        List<BossReading> readings = scanner.scan(lineBuffer);
        List<String> changed = store.applyReadings(readings, now);

        if (debug.get()) {
            for (String boss : changed) {
                BossTimerStore.Entry entry = store.get(boss);
                if (entry != null) SmoleAddon.LOG.info("[BossTimer] {} in {}", boss, BossText.formatClock(entry.remainingSeconds(now)));
            }

            dumpDuplicates(readings);
        }

        if (readings.isEmpty()) dumpUnmatched(now);
    }

    /** Two holograms disagreeing about one boss is the thing that flips a timer back and forth. */
    private void dumpDuplicates(List<BossReading> readings) {
        Map<String, Set<Long>> byBoss = new LinkedHashMap<>();
        for (BossReading reading : readings) {
            byBoss.computeIfAbsent(reading.boss(), key -> new LinkedHashSet<>()).add(reading.remainingSeconds());
        }

        byBoss.forEach((boss, values) -> {
            if (values.size() > 1) SmoleAddon.LOG.info("[BossTimer] {} seen with conflicting timers {}", boss, values);
        });
    }

    /**
     * With nothing matching, the interesting thing is what the holograms actually say — dumped
     * rate-limited so the patterns can be fixed from the log when the server rewords them.
     */
    private void dumpUnmatched(long now) {
        if (!debug.get() || now - lastDebugDump < DEBUG_DUMP_INTERVAL_MS) return;

        lastDebugDump = now;
        SmoleAddon.LOG.info("[BossTimer] no boss holograms matched in {} nearby lines, sample:", lineBuffer.size());

        int shown = 0;
        for (HologramLine line : lineBuffer) {
            String text = BossText.clean(line.text());
            if (text.isEmpty()) continue;

            SmoleAddon.LOG.info("[BossTimer]   \"{}\"", text);
            if (++shown >= DEBUG_DUMP_LINES) break;
        }
    }

    private static String hologramText(Entity entity) {
        if (entity instanceof Display.TextDisplay display) {
            Display.TextDisplay.TextRenderState state = display.textRenderState();
            return state == null || state.text() == null ? null : state.text().getString();
        }

        if (!entity.hasCustomName()) return null;

        Component name = entity.getCustomName();
        return name == null ? null : name.getString();
    }

    private void announce(BossTimerStore.Alert alert) {
        long remaining = alert.remainingSeconds();

        if (remaining <= 0) {
            ChatUtils.infoPrefix("Boss", "Босс %s появился.", alert.boss());
        } else if (remaining < 60) {
            ChatUtils.infoPrefix("Boss", "Босс %s появится через %d сек.", alert.boss(), remaining);
        } else {
            // Spelled out as a clock past a minute: "через 120 сек." reads like a misparse.
            ChatUtils.infoPrefix("Boss", "Босс %s появится через %s.", alert.boss(), BossText.formatClock(remaining));
        }
    }

    private boolean serverMatches() {
        String filter = serverFilter.get().trim().toLowerCase(Locale.ROOT);
        if (filter.isEmpty()) return true;

        ServerData server = mc.getCurrentServer();
        if (server == null) return false;

        return contains(server.ip, filter) || contains(server.name, filter);
    }

    private static boolean contains(String value, String filter) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(filter);
    }

    private void rebuildScanner() {
        try {
            scanner = new BossHologramScanner(timePattern.get(), namePattern.get());
        } catch (PatternSyntaxException e) {
            scanner = new BossHologramScanner();
            warning("Invalid pattern, falling back to defaults: %s", e.getDescription());
        }
    }

    @Override
    public WWidget getWidget(GuiTheme theme) {
        WTable table = theme.table();

        WButton clear = table.add(theme.button("Clear timers")).expandX().minWidth(100).widget();
        clear.action = () -> {
            store.clear();
            BossTimerStorage.save(store, BossTimerStorage.defaultFile());
        };

        return table;
    }
}
