package ru.smole.addon.util;

import lombok.experimental.UtilityClass;
import net.minecraft.client.Minecraft;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.world.InteractionHand;

/**
 * A main-hand attack/dig swing the way 26.3 vanilla does it.
 *
 * <p>Up to 26.2 {@code LocalPlayer.swing(hand)} animated and sent {@code ServerboundSwingPacket}
 * in one call. 26.3 split them: {@code swing(hand, animation, false)} only animates, and
 * {@code Minecraft.startAttack}/{@code continueAttack} send {@link ServerboundPunchPacket}
 * themselves right after. Calling just {@code swing} would drop the packet Grim's
 * NoSwingBreak and FastBreak read.
 */
@UtilityClass
public class Swing {

    public void mainHand(Minecraft mc) {
        mc.player.swing(InteractionHand.MAIN_HAND, mc.player.getMainHandItem().getAttackAnimation(), false);
        mc.player.connection.send(ServerboundPunchPacket.INSTANCE);
    }
}
