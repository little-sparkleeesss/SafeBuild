package com.safety.vision;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CameraWorkerLogicTest {

    private static Config config(Map<String, String> overrides) {
        Map<String, String> env = new HashMap<>();
        env.put("INTERNAL_API_TOKEN", "tok");
        env.putAll(overrides);
        return Config.fromEnv(env);
    }

    private static CameraWorker worker(Config config) {
        return new CameraWorker(
                config,
                new CameraInfo("cam-1", "Cam", "p1", "P1", "/tmp/video.mp4"),
                new InferenceClient("http://127.0.0.1:1/v1/infer", "tok", 500),
                new BackendClient("http://127.0.0.1:1", "tok", 500),
                new SnapshotWriter(Path.of("/tmp/vision-worker-test-unused"), "/snapshots/"));
    }

    @Test
    void findBestHitSelectsHighestScoreNoHelmetAboveThreshold() {
        CameraWorker worker = worker(config(Map.of("CONFIDENCE_THRESHOLD", "0.60")));
        List<Detection> detections = List.of(
                new Detection("HELMET", 0.99, new double[] {0, 0, 20, 20}),
                new Detection("NO_HELMET", 0.59, new double[] {10, 10, 30, 30}),
                new Detection("NO_HELMET", 0.91, new double[] {40.4, 29.6, 159.5, 150.2}),
                new Detection("NO_HELMET", 0.80, new double[] {5, 5, 20, 20}));

        CameraWorker.BestHit best = worker.findBestHit(detections, 320, 240);
        assertEquals(0.91, best.score());
        assertArrayEquals(new int[] {40, 30, 160, 150}, best.bbox());
    }

    @Test
    void findBestHitAcceptsExactThresholdScore() {
        CameraWorker worker = worker(config(Map.of("CONFIDENCE_THRESHOLD", "0.60")));
        CameraWorker.BestHit best = worker.findBestHit(
                List.of(new Detection("NO_HELMET", 0.60, new double[] {1, 1, 10, 10})), 100, 100);
        assertEquals(0.60, best.score());
    }

    @Test
    void findBestHitIgnoresNonHitsInvalidBoxesAndOutsideBoxes() {
        CameraWorker worker = worker(config(Map.of("CONFIDENCE_THRESHOLD", "0.60")));
        List<Detection> detections = List.of(
                new Detection("HELMET", 0.99, new double[] {1, 1, 10, 10}),
                new Detection("NO_HELMET", 0.59, new double[] {1, 1, 10, 10}),
                new Detection("no_helmet", 0.95, new double[] {1, 1, 10, 10}), // label is case-sensitive
                new Detection("NO_HELMET", 0.95, new double[] {1, 1, 10}), // wrong length
                new Detection("NO_HELMET", 0.95, new double[] {10, 10, 5, 20}), // reversed
                new Detection("NO_HELMET", 0.95, new double[] {Double.NaN, 1, 10, 10}),
                new Detection("NO_HELMET", 0.95, new double[] {500, 500, 600, 600}), // entirely outside frame
                new Detection("NO_HELMET", Double.NaN, new double[] {1, 1, 10, 10}));
        assertNull(worker.findBestHit(detections, 320, 240));
        assertNull(worker.findBestHit(List.of(), 320, 240));
        assertNull(worker.findBestHit(null, 320, 240));
    }

    @Test
    void findBestHitClampsPartiallyOutsideBox() {
        CameraWorker worker = worker(config(Map.of("CONFIDENCE_THRESHOLD", "0.60")));
        CameraWorker.BestHit best = worker.findBestHit(
                List.of(new Detection("NO_HELMET", 0.88, new double[] {-20, -10, 400, 300})), 320, 240);
        assertArrayEquals(new int[] {0, 0, 320, 240}, best.bbox());
        assertEquals(0.88, best.score());
    }

    @Test
    void tieBreakKeepsFirstHighestScore() {
        CameraWorker worker = worker(config(Map.of("CONFIDENCE_THRESHOLD", "0.60")));
        CameraWorker.BestHit best = worker.findBestHit(List.of(
                new Detection("NO_HELMET", 0.85, new double[] {1, 2, 30, 40}),
                new Detection("NO_HELMET", 0.85, new double[] {50, 60, 70, 80})), 320, 240);
        assertArrayEquals(new int[] {1, 2, 30, 40}, best.bbox());
    }

    @Test
    void inferBackoffGrowsExponentiallyAndCapsAtTenSeconds() {
        assertEquals(250, CameraWorker.inferBackoffMs(250, 1));
        assertEquals(500, CameraWorker.inferBackoffMs(250, 2));
        assertEquals(1000, CameraWorker.inferBackoffMs(250, 3));
        assertEquals(2000, CameraWorker.inferBackoffMs(250, 4));
        assertEquals(4000, CameraWorker.inferBackoffMs(250, 5));
        assertEquals(8000, CameraWorker.inferBackoffMs(250, 6));
        assertEquals(10000, CameraWorker.inferBackoffMs(250, 7));
        assertEquals(10000, CameraWorker.inferBackoffMs(250, 50));

        assertEquals(1000, CameraWorker.inferBackoffMs(1000, 1));
        assertEquals(2000, CameraWorker.inferBackoffMs(1000, 2));
        assertEquals(4000, CameraWorker.inferBackoffMs(1000, 3));
        assertEquals(8000, CameraWorker.inferBackoffMs(1000, 4));
        assertEquals(10000, CameraWorker.inferBackoffMs(1000, 5));
    }

    @Test
    void reconnectDelayStaysWithinBoundsAndGrows() {
        Config config = config(Map.of("RECONNECT_MIN_MS", "1000", "RECONNECT_MAX_MS", "10000"));
        CameraWorker worker = worker(config);
        for (int attempt = 0; attempt <= 20; attempt++) {
            for (int i = 0; i < 50; i++) {
                long delay = worker.nextReconnectDelay(attempt);
                assertTrue(delay >= 1000 && delay <= 10000, "delay out of range: " + delay);
            }
        }
        // Attempt 0 stays around min; high attempts hit the cap.
        assertTrue(worker.nextReconnectDelay(0) <= 1200);
        assertTrue(worker.nextReconnectDelay(10) <= 10000);
        assertTrue(worker.nextReconnectDelay(10) >= 8000);
    }

    @Test
    void reconnectDelayFixedWhenMinEqualsMax() {
        CameraWorker worker = worker(config(Map.of("RECONNECT_MIN_MS", "300", "RECONNECT_MAX_MS", "300")));
        for (int attempt = 0; attempt < 10; attempt++) {
            assertEquals(300, worker.nextReconnectDelay(attempt));
        }
    }
}
