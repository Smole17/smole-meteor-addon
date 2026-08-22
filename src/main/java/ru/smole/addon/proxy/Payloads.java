package ru.smole.addon.proxy;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

/**
 * Packet payloads through the game's own codecs. Every packet the proxy reads or writes
 * binds a plain {@link FriendlyByteBuf}, so none of this needs registry access — which is
 * what lets the proxy run before the client has joined anything.
 */
final class Payloads {

    private Payloads() {
    }

    static <T> byte[] encode(StreamCodec<? super FriendlyByteBuf, T> codec, T value) {
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            codec.encode(buf, value);
            byte[] out = new byte[buf.readableBytes()];
            buf.readBytes(out);
            return out;
        } finally {
            buf.release();
        }
    }

    static <T> T decode(StreamCodec<? super FriendlyByteBuf, T> codec, byte[] payload) {
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.wrappedBuffer(payload));
        try {
            return codec.decode(buf);
        } finally {
            buf.release();
        }
    }

    /** The first varint of a payload, for packets the proxy inspects but never decodes. */
    static int leadingVarInt(byte[] payload) {
        int value = 0;
        for (int i = 0, shift = 0; i < payload.length && shift < 35; i++, shift += 7) {
            int b = payload[i] & 0xFF;
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return value;
        }
        return -1;
    }
}
