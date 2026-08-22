package ru.smole.addon.proxy;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * The Minecraft wire format, at the level the proxy needs it: a varint length, then a body
 * that is either {@code varint id + payload} or, once the server has set a compression
 * threshold, {@code varint uncompressedLength + zlib}.
 *
 * <p>Bodies are the unit of relaying. A frame the proxy merely passes through is never
 * decoded and never re-encoded; {@link #peekId} inflates at most a few bytes so the
 * controller can decide whether a packet is one it acts on.
 */
public final class FrameCodec {

    /** Threshold value meaning "the server has not enabled compression". */
    public static final int NO_COMPRESSION = -1;

    /** Refuses lengths no legitimate packet reaches, so a hostile peer cannot ask for a huge array. */
    private static final int MAX_FRAME_BYTES = 1 << 23;

    private FrameCodec() {
    }

    public static byte[] readFrame(InputStream in) throws IOException {
        int length = readVarInt(in);
        if (length < 0 || length > MAX_FRAME_BYTES) throw new IOException("frame length out of range: " + length);

        byte[] body = new byte[length];
        int read = 0;
        while (read < length) {
            int n = in.read(body, read, length - read);
            if (n < 0) throw new EOFException("stream ended mid-frame");
            read += n;
        }
        return body;
    }

    public static void writeFrame(OutputStream out, byte[] body) throws IOException {
        writeVarInt(out, body.length);
        out.write(body);
        out.flush();
    }

    public static PacketData decode(byte[] body, int threshold) throws IOException {
        Cursor cursor = plainCursor(body, threshold);
        int id = cursor.readVarInt();
        return new PacketData(id, cursor.rest());
    }

    public static int peekId(byte[] body, int threshold) throws IOException {
        if (threshold < 0) return new Cursor(body, 0).readVarInt();

        Cursor cursor = new Cursor(body, 0);
        int dataLength = cursor.readVarInt();
        if (dataLength == 0) return new Cursor(body, cursor.pos()).readVarInt();
        if (dataLength < 0) throw new IOException("uncompressed length out of range: " + dataLength);

        Inflater inflater = new Inflater();
        try {
            inflater.setInput(body, cursor.pos(), body.length - cursor.pos());
            byte[] head = new byte[5];
            int n = inflater.inflate(head);
            if (n <= 0) throw new IOException("compressed frame produced no output");
            return new Cursor(head, 0, n).readVarInt();
        } catch (DataFormatException e) {
            throw new IOException("malformed compressed frame", e);
        } finally {
            inflater.end();
        }
    }

    public static byte[] encode(PacketData packet, int threshold) {
        byte[] uncompressed = concat(varInt(packet.id()), packet.payload());
        if (threshold < 0) return uncompressed;
        if (uncompressed.length < threshold) return concat(varInt(0), uncompressed);
        return concat(varInt(uncompressed.length), deflate(uncompressed));
    }

    public static int readVarInt(InputStream in) throws IOException {
        int value = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            int b = in.read();
            if (b < 0) throw new EOFException("stream ended inside a varint");
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) return value;
        }
        throw new IOException("varint longer than five bytes");
    }

    public static void writeVarInt(OutputStream out, int value) throws IOException {
        while (true) {
            if ((value & ~0x7F) == 0) {
                out.write(value);
                return;
            }
            out.write((value & 0x7F) | 0x80);
            value >>>= 7;
        }
    }

    private static Cursor plainCursor(byte[] body, int threshold) throws IOException {
        if (threshold < 0) return new Cursor(body, 0);

        Cursor cursor = new Cursor(body, 0);
        int dataLength = cursor.readVarInt();
        if (dataLength == 0) return new Cursor(body, cursor.pos());
        if (dataLength < 0 || dataLength > MAX_FRAME_BYTES) throw new IOException("uncompressed length out of range: " + dataLength);
        return new Cursor(inflate(body, cursor.pos(), dataLength), 0);
    }

    private static byte[] inflate(byte[] body, int offset, int expected) throws IOException {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(body, offset, body.length - offset);
            byte[] out = new byte[expected];
            int written = 0;
            while (written < expected) {
                int n = inflater.inflate(out, written, expected - written);
                if (n == 0) throw new IOException("compressed frame shorter than its declared length");
                written += n;
            }
            return out;
        } catch (DataFormatException e) {
            throw new IOException("malformed compressed frame", e);
        } finally {
            inflater.end();
        }
    }

    private static byte[] deflate(byte[] input) {
        Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION);
        try {
            deflater.setInput(input);
            deflater.finish();
            ByteArrayOutputStream out = new ByteArrayOutputStream(input.length);
            byte[] chunk = new byte[8192];
            while (!deflater.finished()) {
                int n = deflater.deflate(chunk);
                out.write(chunk, 0, n);
            }
            return out.toByteArray();
        } finally {
            deflater.end();
        }
    }

    private static byte[] varInt(int value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(5);
        try {
            writeVarInt(out, value);
        } catch (IOException e) {
            throw new AssertionError("ByteArrayOutputStream does not throw", e);
        }
        return out.toByteArray();
    }

    private static byte[] concat(byte[] head, byte[] tail) {
        byte[] out = new byte[head.length + tail.length];
        System.arraycopy(head, 0, out, 0, head.length);
        System.arraycopy(tail, 0, out, head.length, tail.length);
        return out;
    }

    /** A read position over a byte array; the payload it hands back is the remainder. */
    private static final class Cursor {
        private final byte[] data;
        private final int limit;
        private int pos;

        Cursor(byte[] data, int pos) {
            this(data, pos, data.length);
        }

        Cursor(byte[] data, int pos, int limit) {
            this.data = data;
            this.pos = pos;
            this.limit = limit;
        }

        int readVarInt() throws IOException {
            int value = 0;
            for (int shift = 0; shift < 35; shift += 7) {
                if (pos >= limit) throw new EOFException("body ended inside a varint");
                int b = data[pos++] & 0xFF;
                value |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) return value;
            }
            throw new IOException("varint longer than five bytes");
        }

        int pos() {
            return pos;
        }

        byte[] rest() {
            byte[] out = new byte[limit - pos];
            System.arraycopy(data, pos, out, 0, out.length);
            return out;
        }
    }
}
