package com.safety.vision;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;

/**
 * Annotates a frame with the best NO_HELMET box, encodes JPEG and writes
 * {@code SNAPSHOT_DIR/<eventId>.jpg} via temp file + atomic rename without ever overwriting
 * an existing snapshot.
 */
public final class SnapshotWriter {
    public static final float DEFAULT_JPEG_QUALITY = 0.85f;
    private static final int BBOX_STROKE_WIDTH = 3;
    private static final Color BBOX_COLOR = new Color(255, 0, 0);
    /** Minimal built-in 5x7 pixel glyphs for "NO_HELMET <score>"; avoids AWT font/fontconfig init. */
    private static final Map<Character, String[]> GLYPHS = createGlyphs();
    private static boolean warmedUp;

    /**
     * One-time warm-up of Java2D and the JPEG ImageIO writer. The first annotate/encode call
     * can take noticeably longer than subsequent ones; running it once when a worker starts
     * keeps that cost off the first confirmed event.
     */
    public static synchronized void warmUp() {
        if (warmedUp) {
            return;
        }
        try {
            BufferedImage tiny = new BufferedImage(32, 24, BufferedImage.TYPE_INT_RGB);
            annotate(tiny, new int[] {2, 2, 28, 20}, 0.9);
            encodeJpeg(tiny, DEFAULT_JPEG_QUALITY);
        } catch (Throwable ignored) {
            // Warm-up is best-effort; real snapshot writes report their own errors.
        } finally {
            warmedUp = true;
        }
    }

    private final Path snapshotDir;
    private final String publicPrefix;
    private final float jpegQuality;

    public SnapshotWriter(Path snapshotDir, String publicPrefix) {
        this(snapshotDir, publicPrefix, DEFAULT_JPEG_QUALITY);
    }

    public SnapshotWriter(Path snapshotDir, String publicPrefix, float jpegQuality) {
        if (snapshotDir == null) {
            throw new IllegalArgumentException("snapshotDir must not be null");
        }
        if (!(jpegQuality > 0f && jpegQuality <= 1f)) {
            throw new IllegalArgumentException("jpegQuality must be in (0, 1]");
        }
        this.snapshotDir = snapshotDir;
        this.publicPrefix = Config.normalizePublicPrefix(publicPrefix);
        this.jpegQuality = jpegQuality;
    }

    public Path snapshotDir() {
        return snapshotDir;
    }

    public String snapshotUrl(String eventId) {
        validateEventId(eventId);
        return publicPrefix + eventId + ".jpg";
    }

    /**
     * Draws the clamped bounding box on a copy of {@code source}, encodes it as JPEG and
     * writes it atomically to {@code snapshotDir/<eventId>.jpg}.
     */
    public Path writeAnnotated(BufferedImage source, int[] bbox, double score, String eventId) throws IOException {
        validateEventId(eventId);
        BufferedImage annotated = annotate(source, bbox, score);
        byte[] jpeg = encodeJpeg(annotated, jpegQuality);
        return writeAtomically(jpeg, eventId + ".jpg");
    }

    /**
     * Returns an RGB copy of {@code source} with the clamped bbox drawn as a red 3 px rectangle
     * and a label tag rendered with a built-in pixel font (fully headless-safe, no font
     * packages or fontconfig needed). The label is skipped when the image is too small to fit
     * the tag.
     */
    public static BufferedImage annotate(BufferedImage source, int[] bbox, Double score) {
        if (source == null) {
            throw new IllegalArgumentException("source image must not be null");
        }
        int width = source.getWidth();
        int height = source.getHeight();
        BufferedImage out = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.drawImage(source, 0, 0, null);

            int[] c = BboxUtil.clampInts(bbox, width, height);
            if (!BboxUtil.isNonEmpty(c)) {
                return out;
            }
            g.setColor(BBOX_COLOR);
            g.setStroke(new BasicStroke(BBOX_STROKE_WIDTH, BasicStroke.CAP_SQUARE, BasicStroke.JOIN_MITER));
            g.drawRect(c[0], c[1], c[2] - c[0], c[3] - c[1]);

            drawLabel(g, c, score, width, height);
        } finally {
            g.dispose();
        }
        return out;
    }

    private static void drawLabel(Graphics2D g, int[] box, Double score, int width, int height) {
        String text = score == null
                ? "NO_HELMET"
                : String.format(Locale.ROOT, "NO_HELMET %.2f", score);
        int minDim = Math.min(width, height);
        int scale = minDim < 120 ? 1 : Math.max(2, Math.min(4, minDim / 100));
        int cell = 5 * scale;
        int glyphH = 7 * scale;
        int gap = scale;
        int pad = 2 * scale;
        int contentW = text.length() * (cell + gap) - gap;
        int tagW = contentW + pad * 2;
        int tagH = glyphH + pad * 2;
        if (tagW > width || tagH > height) {
            return; // Too small to fit the optional label tag.
        }
        int tagX = box[0];
        int tagY = box[1] - tagH - 1;
        if (tagY < 0) {
            // Not enough room above the box: draw inside its top-left corner just below the border.
            tagY = box[1] + BBOX_STROKE_WIDTH;
        }
        if (tagX + tagW > width) {
            tagX = Math.max(0, width - tagW);
        }
        if (tagY + tagH > height) {
            tagY = Math.max(0, height - tagH);
        }

        g.setColor(BBOX_COLOR);
        g.fillRect(tagX, tagY, tagW, tagH);
        g.setColor(Color.WHITE);
        int cursorX = tagX + pad;
        int cursorY = tagY + pad;
        for (int i = 0; i < text.length(); i++) {
            String[] rows = GLYPHS.get(text.charAt(i));
            if (rows != null) {
                for (int r = 0; r < 7; r++) {
                    String row = rows[r];
                    for (int col = 0; col < 5; col++) {
                        if (row.charAt(col) == '1') {
                            g.fillRect(cursorX + col * scale, cursorY + r * scale, scale, scale);
                        }
                    }
                }
            }
            cursorX += cell + gap;
        }
    }

    private static Map<Character, String[]> createGlyphs() {
        Map<Character, String[]> m = new HashMap<>();
        m.put(' ', rows("00000", "00000", "00000", "00000", "00000", "00000", "00000"));
        m.put('.', rows("00000", "00000", "00000", "00000", "00000", "00110", "00110"));
        m.put('0', rows("01110", "10001", "10011", "10101", "11001", "10001", "01110"));
        m.put('1', rows("00100", "01100", "00100", "00100", "00100", "00100", "01110"));
        m.put('2', rows("01110", "10001", "00001", "00010", "00100", "01000", "11111"));
        m.put('3', rows("11110", "00001", "00001", "01110", "00001", "00001", "11110"));
        m.put('4', rows("00010", "00110", "01010", "10010", "11111", "00010", "00010"));
        m.put('5', rows("11111", "10000", "11110", "00001", "00001", "10001", "01110"));
        m.put('6', rows("00110", "01000", "10000", "11110", "10001", "10001", "01110"));
        m.put('7', rows("11111", "00001", "00010", "00100", "01000", "01000", "01000"));
        m.put('8', rows("01110", "10001", "10001", "01110", "10001", "10001", "01110"));
        m.put('9', rows("01110", "10001", "10001", "01111", "00001", "00010", "01100"));
        m.put('N', rows("10001", "11001", "10101", "10101", "10011", "10001", "10001"));
        m.put('O', rows("01110", "10001", "10001", "10001", "10001", "10001", "01110"));
        m.put('H', rows("10001", "10001", "10001", "11111", "10001", "10001", "10001"));
        m.put('E', rows("11111", "10000", "10000", "11110", "10000", "10000", "11111"));
        m.put('L', rows("10000", "10000", "10000", "10000", "10000", "10000", "11111"));
        m.put('M', rows("10001", "11011", "10101", "10101", "10001", "10001", "10001"));
        m.put('T', rows("11111", "00100", "00100", "00100", "00100", "00100", "00100"));
        return Collections.unmodifiableMap(m);
    }

    private static String[] rows(String... rows) {
        return rows;
    }

    /** Encodes the image to JPEG bytes with the given compression quality (0..1]. */
    public static byte[] encodeJpeg(BufferedImage image, float quality) throws IOException {
        if (image == null) {
            throw new IllegalArgumentException("image must not be null");
        }
        if (!(quality > 0f && quality <= 1f)) {
            throw new IllegalArgumentException("quality must be in (0, 1]");
        }
        BufferedImage rgb = toIntRgb(image);
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            throw new IOException("No JPEG ImageWriter available");
        }
        ImageWriter writer = writers.next();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(baos)) {
            if (ios == null) {
                throw new IOException("Cannot create image output stream");
            }
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(quality);
            writer.write(null, new IIOImage(rgb, null, null), param);
            ios.flush();
        } finally {
            writer.dispose();
        }
               return baos.toByteArray();
    }

    private static BufferedImage toIntRgb(BufferedImage image) {
        if (image.getType() == BufferedImage.TYPE_INT_RGB) {
            return image;
        }
        int w = image.getWidth();
        int h = image.getHeight();
        BufferedImage rgb = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = rgb.createGraphics();
        try {
            g.drawImage(image, 0, 0, null);
        } finally {
            g.dispose();
        }
        return rgb;
    }

    private Path writeAtomically(byte[] bytes, String filename) throws IOException {
        Files.createDirectories(snapshotDir);
        Path target = snapshotDir.resolve(filename);
        if (Files.exists(target)) {
            throw new FileAlreadyExistsException(target.toString());
        }
        Path tmp = Files.createTempFile(snapshotDir, "." + filename + "-", ".tmp");
        try {
            Files.write(tmp, bytes);
            makeWorldReadable(tmp);
            // Re-check right before the rename; atomic move does not replace on this path
            // because we verified absence, and a duplicate eventId is generated only once.
            if (Files.exists(target)) {
                throw new FileAlreadyExistsException(target.toString());
            }
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target);
            }
            return target;
        } catch (IOException | RuntimeException e) {
            try {
                Files.deleteIfExists(tmp);
            } catch (IOException ignored) {
                // Best-effort cleanup of the temp file.
            }
            throw e;
        }
    }

    private static void makeWorldReadable(Path file) {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
        } catch (IOException | UnsupportedOperationException ignored) {
            // Non-POSIX filesystem: keep default permissions.
        }
    }

    private static void validateEventId(String eventId) {
        if (eventId == null || !eventId.matches("[A-Za-z0-9_-]{1,128}")) {
            throw new IllegalArgumentException("eventId must match [A-Za-z0-9_-]{1,128}");
        }
    }
}
