package ru.smole.addon.proxy;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import org.junit.jupiter.api.Test;

class FrameCodecTest {

    private static byte[] payload(int size, int seed) {
        byte[] out = new byte[size];
        for (int i = 0; i < size; i++) out[i] = (byte) ((i * 31 + seed) & 0xFF);
        return out;
    }

    @Test
    void varint_round_trip_for_edge_values() throws IOException {
        int[] values = {0, 1, 127, 128, 255, 2097151, Integer.MAX_VALUE, -1};
        for (int value : values) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            FrameCodec.writeVarInt(out, value);
            assertEquals(value, FrameCodec.readVarInt(new ByteArrayInputStream(out.toByteArray())));
        }
    }

    @Test
    void frame_round_trip_without_compression() throws IOException {
        PacketData packet = new PacketData(0x2A, payload(40, 7));
        byte[] body = FrameCodec.encode(packet, FrameCodec.NO_COMPRESSION);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        FrameCodec.writeFrame(out, body);
        byte[] read = FrameCodec.readFrame(new ByteArrayInputStream(out.toByteArray()));

        PacketData decoded = FrameCodec.decode(read, FrameCodec.NO_COMPRESSION);
        assertEquals(0x2A, decoded.id());
        assertArrayEquals(packet.payload(), decoded.payload());
    }

    @Test
    void below_threshold_stays_uncompressed() throws IOException {
        PacketData packet = new PacketData(3, payload(10, 1));
        byte[] body = FrameCodec.encode(packet, 256);

        assertEquals(0, body[0], "a sub-threshold packet is prefixed with a zero data length");
        PacketData decoded = FrameCodec.decode(body, 256);
        assertEquals(3, decoded.id());
        assertArrayEquals(packet.payload(), decoded.payload());
    }

    @Test
    void at_threshold_is_deflated() throws IOException {
        // id occupies one varint byte, so a payload of threshold-1 makes the packet exactly threshold bytes
        int threshold = 64;
        PacketData packet = new PacketData(3, payload(threshold - 1, 5));
        byte[] body = FrameCodec.encode(packet, threshold);

        assertNotEquals(0, body[0], "a packet at the threshold is deflated and carries its real length");
        PacketData decoded = FrameCodec.decode(body, threshold);
        assertEquals(3, decoded.id());
        assertArrayEquals(packet.payload(), decoded.payload());
    }

    @Test
    void one_byte_below_threshold_is_not_deflated() throws IOException {
        int threshold = 64;
        PacketData packet = new PacketData(3, payload(threshold - 2, 5));
        byte[] body = FrameCodec.encode(packet, threshold);

        assertEquals(0, body[0]);
        assertEquals(3, FrameCodec.decode(body, threshold).id());
    }

    @Test
    void peek_id_agrees_with_decode_in_every_mode() throws IOException {
        PacketData big = new PacketData(0x7F, payload(4096, 3));
        PacketData small = new PacketData(0x05, payload(4, 3));

        assertEquals(0x7F, FrameCodec.peekId(FrameCodec.encode(big, FrameCodec.NO_COMPRESSION), FrameCodec.NO_COMPRESSION));
        assertEquals(0x7F, FrameCodec.peekId(FrameCodec.encode(big, 256), 256));
        assertEquals(0x05, FrameCodec.peekId(FrameCodec.encode(small, 256), 256));
    }

    @Test
    void truncated_frame_reports_end_of_stream() {
        byte[] wire = {10, 1, 2, 3};
        assertThrows(EOFException.class, () -> FrameCodec.readFrame(new ByteArrayInputStream(wire)));
    }

    @Test
    void oversized_frame_length_is_refused() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertThrows(IOException.class, () -> {
            FrameCodec.writeVarInt(out, 1 << 26);
            FrameCodec.readFrame(new ByteArrayInputStream(out.toByteArray()));
        });
    }

    @Test
    void negative_inner_data_length_varint_throws_ioexception() throws IOException {
        // Write -1 as a varint into the body, followed by some arbitrary bytes
        ByteArrayOutputStream bodyOut = new ByteArrayOutputStream();
        FrameCodec.writeVarInt(bodyOut, -1);
        bodyOut.write(new byte[]{1, 2, 3});
        byte[] body = bodyOut.toByteArray();

        // Should throw IOException, not NegativeArraySizeException
        assertThrows(IOException.class, () -> FrameCodec.decode(body, 256));
    }
}
