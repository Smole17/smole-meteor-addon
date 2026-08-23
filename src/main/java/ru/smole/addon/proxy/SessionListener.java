package ru.smole.addon.proxy;

/** What the module wants to know about a session. Every method is optional. */
public interface SessionListener {

    SessionListener NONE = new SessionListener() {
    };

    default void onClientJoined(ClientId client) {
    }

    default void onClientLeft(ClientId client) {
    }

    default void onControlChanged(ClientId active) {
    }

    default void onSessionEnded(String reason) {
    }
}
