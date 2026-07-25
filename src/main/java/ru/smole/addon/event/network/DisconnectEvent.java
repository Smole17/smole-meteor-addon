package ru.smole.addon.event.network;

import lombok.Data;
import lombok.RequiredArgsConstructor;

/** The connection ended — kicked, timed out, or dropped. Carries the server's reason. */
@RequiredArgsConstructor
@Data
public class DisconnectEvent {

    private final String reason;
}
