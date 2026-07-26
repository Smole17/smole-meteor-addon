package ru.smole.addon.bot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/**
 * The trap this class exists for: {@code WebSocket.Listener.onText} delivers one
 * logical message as several calls, and a gateway payload of any size arrives split.
 * Treating each call as a whole message yields unparseable JSON at random.
 */
class FrameAccumulatorTest {

    @Test
    void single_complete_frame_passes_straight_through() {
        FrameAccumulator a = new FrameAccumulator();
        assertEquals("{\"op\":11}", a.accept("{\"op\":11}", true));
    }

    @Test
    void three_frames_reassemble_into_one_message() {
        FrameAccumulator a = new FrameAccumulator();
        assertNull(a.accept("{\"op\"", false));
        assertNull(a.accept(":10,\"d\":", false));
        assertEquals("{\"op\":10,\"d\":{}}", a.accept("{}}", true));
    }

    @Test
    void the_buffer_is_empty_again_for_the_next_message() {
        FrameAccumulator a = new FrameAccumulator();
        a.accept("first", true);
        assertEquals("second", a.accept("second", true));
    }

    @Test
    void reset_discards_a_half_received_message() {
        FrameAccumulator a = new FrameAccumulator();
        a.accept("{\"op\"", false);
        a.reset();
        assertEquals("{\"op\":11}", a.accept("{\"op\":11}", true));
    }
}
