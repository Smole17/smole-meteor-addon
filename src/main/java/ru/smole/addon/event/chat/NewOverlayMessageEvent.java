package ru.smole.addon.event.chat;

import lombok.Data;
import lombok.RequiredArgsConstructor;
import net.minecraft.text.Text;

@RequiredArgsConstructor
@Data
public class NewOverlayMessageEvent {
    
    private final Text message;
}
