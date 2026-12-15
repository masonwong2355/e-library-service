package com.example.elibrary;

import java.awt.Color;
import java.awt.Font;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import javax.imageio.ImageIO;

/** Small page images for tests, built in memory so no file has to be shipped or generated. */
final class PageFixtures {

    private PageFixtures() {
    }

    /** A real, decodable PNG with the label drawn on it. Each label gives different bytes. */
    static byte[] png(String label) {
        var image = new BufferedImage(160, 90, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        graphics.setColor(Color.WHITE);
        graphics.fillRect(0, 0, 160, 90);
        graphics.setColor(Color.BLACK);
        graphics.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 12));
        graphics.drawString(label, 8, 48);
        graphics.dispose();
        try (var out = new ByteArrayOutputStream()) {
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * A file with the structure that marks a WebP ("RIFF", a size, "WEBP", then a chunk) and the label as its payload.
     * The storage checks that signature; it is not an image a browser could show, and each label gives different bytes.
     */
    static byte[] webp(String label) {
        byte[] payload = label.getBytes(StandardCharsets.UTF_8);
        int chunk = payload.length + (payload.length % 2);                // chunks are padded to an even length
        var out = ByteBuffer.allocate(20 + chunk).order(ByteOrder.LITTLE_ENDIAN);
        out.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(12 + chunk)
                .put("WEBP".getBytes(StandardCharsets.US_ASCII))
                .put("VP8L".getBytes(StandardCharsets.US_ASCII)).putInt(payload.length).put(payload);
        return out.array();
    }
}
