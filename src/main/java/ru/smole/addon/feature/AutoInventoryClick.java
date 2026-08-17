package ru.smole.addon.feature;

import java.util.List;

import com.google.common.primitives.Shorts;
import com.google.common.primitives.SignedBytes;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import meteordevelopment.meteorclient.settings.Setting;
import meteordevelopment.meteorclient.settings.SettingGroup;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.network.HashedStack;
import ru.smole.addon.SmoleAddon;
import ru.smole.addon.event.inventory.InventoryOpenEvent;
import ru.smole.addon.setting.InventoryClickListSetting;
import ru.smole.addon.util.TextUtil;

public class AutoInventoryClick extends Module {

    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    public final Setting<List<ClickRow>> rows = sgGeneral.add(new InventoryClickListSetting.Builder()
            .name("entries")
            .description("Title -> slot clicks. One row per (title, slot). Multiple rows may share the same title; they fire in list order and the first row's hidden flag wins.")
            .build()
    );

    public AutoInventoryClick() {
        super(SmoleAddon.CATEGORY, "auto-inventory-click", "Click configured slots in inventories whose title matches a configured entry.");
    }

    @EventHandler
    private void onInventoryOpen(InventoryOpenEvent event) {
        String title = TextUtil.uncolored(event.getTitle().getString());

        List<ClickRow> matches = rows.get().stream()
                .filter(row -> !row.title().isEmpty() && title.contains(row.title()))
                .toList();

        if (matches.isEmpty()) return;

        event.setHidden(matches.getFirst().hidden());

        for (ClickRow row : matches) {
            clickSlot(event.getSyncId(), row.slot(), row.clickType().button, row.clickType().actionType);
        }

        mc.getConnection().send(new ServerboundContainerClosePacket(event.getSyncId()));
    }

    public static void clickSlot(int syncId, int slotId, int button, ContainerInput actionType) {
        ClientPacketListener networkHandler = Minecraft.getInstance().getConnection();
        if (networkHandler == null) return;

        networkHandler.send(new ServerboundContainerClickPacket(
                syncId,
                0,
                Shorts.checkedCast(slotId),
                SignedBytes.checkedCast(button),
                actionType,
                new Int2ObjectOpenHashMap<>(),
                HashedStack.EMPTY
        ));
    }
}
