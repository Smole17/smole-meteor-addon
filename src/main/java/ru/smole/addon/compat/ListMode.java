package ru.smole.addon.compat;

public enum ListMode {
    Whitelist,
    Blacklist;

    public boolean allows(boolean contains) {
        return this == Whitelist ? contains : !contains;
    }
}
