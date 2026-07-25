package ru.smole.addon.feature.superminer.webhook;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JpegEncoderTest {

    private static int[] gradient(int w, int h) {
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                px[y * w + x] = 0xFF000000 | ((x * 255 / Math.max(1, w - 1)) << 16) | (y & 0xFF);
            }
        }
        return px;
    }

    private static BufferedImage decode(byte[] jpeg) throws IOException {
        return ImageIO.read(new ByteArrayInputStream(jpeg));
    }

    @Test
    void the_output_is_a_readable_jpeg() throws IOException {
        byte[] jpeg = JpegEncoder.encode(gradient(64, 32), 64, 32, 64, 0.85f);
        assertEquals((byte) 0xFF, jpeg[0]);
        assertEquals((byte) 0xD8, jpeg[1]);
        assertTrue(decode(jpeg) != null);
    }

    @Test
    void downscaling_preserves_the_aspect_ratio() throws IOException {
        BufferedImage out = decode(JpegEncoder.encode(gradient(1920, 1080), 1920, 1080, 1280, 0.85f));
        assertEquals(1280, out.getWidth());
        assertEquals(720, out.getHeight());
    }

    @Test
    void an_image_already_narrower_than_the_target_is_left_alone() throws IOException {
        BufferedImage out = decode(JpegEncoder.encode(gradient(200, 100), 200, 100, 1280, 0.85f));
        assertEquals(200, out.getWidth());
        assertEquals(100, out.getHeight());
    }

    @Test
    void the_scaled_height_never_collapses_to_zero() {
        // A very wide, very short frame must still produce a legal image.
        assertEquals(1, JpegEncoder.scaledHeight(4000, 3, 100));
        assertEquals(720, JpegEncoder.scaledHeight(1920, 1080, 1280));
    }

    @Test
    void lower_quality_produces_a_smaller_file() throws IOException {
        int[] px = gradient(640, 480);
        int high = JpegEncoder.encode(px, 640, 480, 640, 0.95f).length;
        int low = JpegEncoder.encode(px, 640, 480, 640, 0.4f).length;
        assertTrue(low < high, "low=" + low + " high=" + high);
    }

    @Test
    void a_downscaled_frame_lands_well_under_discords_limit() throws IOException {
        byte[] jpeg = JpegEncoder.encode(gradient(1920, 1080), 1920, 1080, 1280, 0.85f);
        assertTrue(jpeg.length < 1_000_000, "encoded to " + jpeg.length + " bytes");
    }

    @Test
    void a_pixel_array_that_does_not_match_the_dimensions_is_rejected_loudly() {
        // Silently sending a corrupt image would be worse than not sending one.
        assertThrows(IllegalArgumentException.class,
            () -> JpegEncoder.encode(new int[10], 64, 32, 64, 0.85f));
    }
}
