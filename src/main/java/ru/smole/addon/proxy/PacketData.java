package ru.smole.addon.proxy;

/**
 * One packet with framing and compression undone: its protocol id and the payload that
 * follows it. The payload is not copied — nothing in this package mutates one.
 */
public record PacketData(int id, byte[] payload) {
}
