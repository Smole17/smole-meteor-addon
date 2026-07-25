package ru.smole.addon.feature.superminer.webhook;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/**
 * Turns a captured frame into something small enough to upload.
 *
 * <p>JPEG rather than PNG, and downscaled rather than native: a 1920x1080 PNG frame is
 * several megabytes, which is slow to upload on a connection already carrying a game
 * and flirts with Discord's attachment cap. A 1280-wide JPEG is a couple of hundred
 * kilobytes and just as readable on the phone this is going to.
 *
 * <p>Pure — {@code BufferedImage} and {@code ImageIO} only, no GL and no Minecraft — so
 * it runs off the game thread and is testable without a client.
 */
public final class JpegEncoder {

    private JpegEncoder() {}

    /** @return the height that keeps the aspect ratio, never less than 1. */
    public static int scaledHeight(int width, int height, int targetWidth) {
        if (width <= 0) return 1;
        if (targetWidth >= width) return Math.max(1, height);
        return Math.max(1, Math.round(height * (targetWidth / (float) width)));
    }

    /**
     * @param argb        pixels in ARGB, row-major, length exactly {@code width * height}
     * @param targetWidth downscale target; a frame already narrower is left alone
     * @param quality     JPEG quality, 0..1
     */
    public static byte[] encode(int[] argb, int width, int height, int targetWidth, float quality)
            throws IOException {
        if (argb == null || width <= 0 || height <= 0) {
            throw new IllegalArgumentException("empty frame");
        }
        if (argb.length != width * height) {
            throw new IllegalArgumentException(
                "pixel array is " + argb.length + " but " + width + "x" + height
                    + " needs " + (width * height));
        }

        // TYPE_INT_RGB, not ARGB: JPEG has no alpha channel, and handing an alpha
        // raster to the JPEG writer produces either a failure or inverted colours.
        BufferedImage source = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        source.setRGB(0, 0, width, height, argb, 0, width);

        BufferedImage out = source;
        if (targetWidth > 0 && targetWidth < width) {
            int th = scaledHeight(width, height, targetWidth);
            out = new BufferedImage(targetWidth, th, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = out.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.setRenderingHint(RenderingHints.KEY_RENDERING,
                    RenderingHints.VALUE_RENDER_QUALITY);
                g.drawImage(source, 0, 0, targetWidth, th, null);
            } finally {
                g.dispose();
            }
        }

        return write(out, quality);
    }

    private static byte[] write(BufferedImage image, float quality) throws IOException {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) throw new IOException("no JPEG writer available");
        ImageWriter writer = writers.next();
        try {
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(Math.max(0f, Math.min(1f, quality)));
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(1 << 16);
            try (MemoryCacheImageOutputStream stream = new MemoryCacheImageOutputStream(bytes)) {
                writer.setOutput(stream);
                writer.write(null, new IIOImage(image, null, null), param);
            }
            return bytes.toByteArray();
        } finally {
            writer.dispose();
        }
    }
}
