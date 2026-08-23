package ru.smole.addon.proxy;

/** Somewhere frames go: one end of a link, or a recorder in a test. */
public interface FrameSink {

    void send(byte[] frameBody);

    void close();
}
