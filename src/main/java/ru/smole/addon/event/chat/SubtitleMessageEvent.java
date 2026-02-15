package ru.smole.addon.event.chat;

import lombok.Data;
import lombok.RequiredArgsConstructor;
import net.minecraft.text.Text;

@RequiredArgsConstructor
@Data
public class SubtitleMessageEvent {
    
    private final Text message;
}
