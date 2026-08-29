package ru.smole.addon.feature.superminer.notify;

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

public final class JpegEncoder {

    private JpegEncoder() {}

    public static int scaledHeight(int width, int height, int targetWidth) {
        if (width <= 0) return 1;
        if (targetWidth >= width) return Math.max(1, height);
        return Math.max(1, Math.round(height * (targetWidth / (float) width)));
    }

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
