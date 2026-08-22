package ru.smole.addon.proxy;

/** The two connections a session pairs. The primary is whoever logged in first. */
public enum ClientId {
    PRIMARY,
    SECONDARY;

    public ClientId opposite() {
        return this == PRIMARY ? SECONDARY : PRIMARY;
    }
}
