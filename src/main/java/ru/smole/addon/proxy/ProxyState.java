package ru.smole.addon.proxy;

/** What the HUD and the command are allowed to see. Immutable, so any thread may read it. */
public record ProxyState(
    boolean listening,
    boolean primaryOnline,
    boolean secondaryOnline,
    ClientId active,
    String nickname,
    String serverAddress,
    long startedAtMillis) {

    public static final ProxyState OFF = new ProxyState(false, false, false, ClientId.PRIMARY, "", "", 0L);

    public static ProxyState listening(String serverAddress) {
        return new ProxyState(true, false, false, ClientId.PRIMARY, "", serverAddress, 0L);
    }

    public ProxyState withClient(ClientId client, boolean online) {
        return client == ClientId.PRIMARY
            ? new ProxyState(listening, online, secondaryOnline, active, nickname, serverAddress, startedAtMillis)
            : new ProxyState(listening, primaryOnline, online, active, nickname, serverAddress, startedAtMillis);
    }

    public ProxyState withActive(ClientId active) {
        return new ProxyState(listening, primaryOnline, secondaryOnline, active, nickname, serverAddress, startedAtMillis);
    }

    public ProxyState withSession(String nickname, long startedAtMillis) {
        return new ProxyState(listening, primaryOnline, secondaryOnline, active, nickname, serverAddress, startedAtMillis);
    }

    public boolean sessionRunning() {
        return primaryOnline || secondaryOnline;
    }
}
