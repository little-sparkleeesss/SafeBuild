package com.safety.vision;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SnapshotWriterTest {

    @TempDir
    Path tempDir;

    private static BufferedImage blueImage(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setColor(new Color(20, 60, 200));
            g.fillRect(0, 0, width, height);
        } finally {
            g.dispose();
        }
        return image;
    }

    private static boolean isReddish(int rgb) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        return r >= 200 && g <= 70 && b <= 70;
    }

    @Test
    void annotateDrawsRedThreePixelBoxInsideImage() {
        BufferedImage source = blueImage(200, 120);
        BufferedImage annotated = SnapshotWriter.annotate(source, new int[] {50, 30, 150, 100}, 0.91);
        assertEquals(200, annotated.getWidth());
        assertEquals(120, annotated.getHeight());

        // Left edge of the 3 px stroke is centered at x=50 -> pixel (50, 65) is fully red.
        assertTrue(isReddish(annotated.getRGB(50, 65)), "left border should be red");
        // Right edge at x=150.
        assertTrue(isReddish(annotated.getRGB(150, 65)), "right border should be red");
        // Top and bottom edges.
        assertTrue(isReddish(annotated.getRGB(100, 30)), "top border should be red");
        assertTrue(isReddish(annotated.getRGB(100, 100)), "bottom border should be red");
        // Interior keeps the source color (blue-ish), except where the optional label tag sits.
        int interior = annotated.getRGB(120, 80);
        int r = (interior >> 16) & 0xFF;
        int b = interior & 0xFF;
        assertTrue(b > 150 && r < 80, "interior should remain blue, got rgb=" + Integer.toHexString(interior));
        // Original image was not mutated.
        assertEquals(new Color(20, 60, 200).getRGB(), source.getRGB(50, 65));
    }

    @Test
    void annotateClampsBboxToImageBounds() {
        BufferedImage source = blueImage(200, 120);
        // Completely out-of-bounds box (and fractional values) clamps to the full frame.
        BufferedImage annotated = SnapshotWriter.annotate(source, new int[] {-30, -20, 250, 400}, 0.75);
        assertTrue(isReddish(annotated.getRGB(0, 60)), "clamped left edge at x=0");
        assertTrue(isReddish(annotated.getRGB(199, 60)), "clamped right edge at x=width-1");
        assertTrue(isReddish(annotated.getRGB(100, 0)), "clamped top edge at y=0");
        assertTrue(isReddish(annotated.getRGB(100, 119)), "clamped bottom edge at y=height-1");
    }

    @Test
    void annotateHandlesInvalidOrEmptyBboxWithoutDrawing() {
        BufferedImage source = blueImage(80, 60);
        BufferedImage reversed = SnapshotWriter.annotate(source, new int[] {50, 40, 10, 5}, 0.9);
        assertEquals(new Color(20, 60, 200).getRGB(), reversed.getRGB(50, 40));
        BufferedImage empty = SnapshotWriter.annotate(source, new int[] {0, 0, 0, 0}, null);
        assertEquals(new Color(20, 60, 200).getRGB(), empty.getRGB(0, 0));
    }

    @Test
    void bboxUtilValidatesRoundsAndClamps() {
        assertTrue(BboxUtil.isValid(new double[] {1.2, 2.8, 30.4, 40.6}));
        assertFalse(BboxUtil.isValid(null));
        assertFalse(BboxUtil.isValid(new double[] {1, 2, 3}));
        assertFalse(BboxUtil.isValid(new double[] {10, 10, 5, 20}));
        assertFalse(BboxUtil.isValid(new double[] {Double.NaN, 0, 10, 10}));
        assertFalse(BboxUtil.isValid(new double[] {0, 0, Double.POSITIVE_INFINITY, 10}));

        assertArrayEquals(new int[] {1, 3, 30, 41}, BboxUtil.clampToImage(new double[] {1.2, 2.8, 30.4, 40.6}, 100, 100));
        assertArrayEquals(new int[] {0, 0, 100, 100}, BboxUtil.clampToImage(new double[] {-5.4, -0.6, 150.2, 200.9}, 100, 100));
        assertArrayEquals(new int[] {0, 0, 100, 50}, BboxUtil.clampInts(new int[] {-1, 0, 200, 50}, 100, 50));
        assertFalse(BboxUtil.isNonEmpty(new int[] {50, 50, 50, 80}));
    }

    @Test
    void writeAnnotatedCreatesDecodableJpegAndSnapshotUrl() throws IOException {
        SnapshotWriter writer = new SnapshotWriter(tempDir.resolve("snapshots"), "/snapshots/");
        String eventId = "11111111-2222-3333-4444-555555555555";
        BufferedImage source = blueImage(200, 120);

        Path written = writer.writeAnnotated(source, new int[] {50, 30, 150, 100}, 0.91, eventId);

        assertEquals(tempDir.resolve("snapshots").resolve(eventId + ".jpg"), written);
        assertEquals("/snapshots/" + eventId + ".jpg", writer.snapshotUrl(eventId));
        assertTrue(Files.isRegularFile(written));
        byte[] bytes = Files.readAllBytes(written);
        assertTrue(bytes.length > 100);
        assertEquals((byte) 0xFF, bytes[0]);
        assertEquals((byte) 0xD8, bytes[1], "JPEG SOI marker");

        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(bytes));
        assertNotNull(decoded);
        assertEquals(200, decoded.getWidth());
        assertEquals(120, decoded.getHeight());
        assertTrue(isReddish(decoded.getRGB(50, 65)), "JPEG should retain red annotation box");

        // No temp files left behind.
        try (Stream<Path> list = Files.list(tempDir.resolve("snapshots"))) {
            List<Path> files = list.toList();
            assertEquals(1, files.size());
            assertEquals(eventId + ".jpg", files.get(0).getFileName().toString());
        }
    }

    @Test
    void writeAnnotatedNeverOverwritesExistingFile() throws IOException {
        SnapshotWriter writer = new SnapshotWriter(tempDir, "/snapshots/");
        String eventId = "existing-event";
        Path first = writer.writeAnnotated(blueImage(60, 40), new int[] {5, 5, 30, 30}, 0.9, eventId);
        byte[] original = Files.readAllBytes(first);

        BufferedImage other = new BufferedImage(60, 40, BufferedImage.TYPE_INT_RGB);
        assertThrows(FileAlreadyExistsException.class,
                () -> writer.writeAnnotated(other, new int[] {1, 1, 20, 20}, 0.7, eventId));

        assertArrayEquals(original, Files.readAllBytes(first), "first snapshot must stay untouched");
        try (Stream<Path> list = Files.list(tempDir)) {
            List<Path> files = list.toList();
            assertEquals(1, files.size(), "no temp files should remain: " + files);
        }
    }

    @Test
    void snapshotUrlNormalizesPrefixAndRejectsUnsafeEventIds() {
        SnapshotWriter noLeading = new SnapshotWriter(tempDir, "snapshots");
        assertEquals("/snapshots/a.jpg", noLeading.snapshotUrl("a"));
        SnapshotWriter noTrailing = new SnapshotWriter(tempDir, "/snapshots");
        assertEquals("/snapshots/b.jpg", noTrailing.snapshotUrl("b"));
        assertThrows(IllegalArgumentException.class, () -> noTrailing.snapshotUrl("../escape"));
        assertEquals("/snapshots/x.jpg", noTrailing.snapshotUrl("x"));
        assertThrows(IllegalArgumentException.class, () -> noTrailing.snapshotUrl(""));
    }

    @Test
    void annotateDrawsPixelFontLabelTagAboveBox() {
        BufferedImage source = blueImage(320, 240);
        BufferedImage annotated = SnapshotWriter.annotate(source, new int[] {100, 100, 200, 180}, 0.91);
        // Tag is red; pixel glyphs are white. Find white-ish pixels inside the tag strip above the box.
        boolean foundWhiteGlyphPixel = false;
        for (int y = 70; y < 100 && !foundWhiteGlyphPixel; y++) {
            for (int x = 100; x < 280; x++) {
                int rgb = annotated.getRGB(x, y);
                int r = (rgb >> 16) & 0xFF;
                int g = (rgb >> 8) & 0xFF;
                int b = rgb & 0xFF;
                if (r >= 250 && g >= 250 && b >= 250) {
                    foundWhiteGlyphPixel = true;
                    break;
                }
            }
        }
        assertTrue(foundWhiteGlyphPixel, "expected white pixel-font glyphs in label tag");
    }

    @Test
    void annotateIsHeadlessSafeOnTinyImageWithoutLabel() {
        BufferedImage tiny = blueImage(32, 24);
        BufferedImage annotated = SnapshotWriter.annotate(tiny, new int[] {0, 0, 32, 24}, 0.99);
        assertEquals(32, annotated.getWidth());
        assertEquals(24, annotated.getHeight());
        assertTrue(isReddish(annotated.getRGB(0, 12)), "box should still be drawn on tiny image");
    }

    @Test
    void encodeJpegHandlesArgbImages() throws IOException {
        BufferedImage argb = new BufferedImage(32, 24, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = argb.createGraphics();
        try {
            g.setColor(new Color(255, 0, 0, 180));
            g.fillRect(0, 0, 32, 24);
        } finally {
            g.dispose();
        }
        byte[] jpeg = SnapshotWriter.encodeJpeg(argb, 0.85f);
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(jpeg));
        assertNotNull(decoded);
        assertEquals(32, decoded.getWidth());
        assertEquals(24, decoded.getHeight());
    }
}
