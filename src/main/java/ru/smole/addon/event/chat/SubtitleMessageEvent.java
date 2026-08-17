package ru.smole.addon.event.chat;

import lombok.Data;
import lombok.RequiredArgsConstructor;
import net.minecraft.network.chat.Component;

@RequiredArgsConstructor
@Data
public class SubtitleMessageEvent {
    
    private final Component message;
}
