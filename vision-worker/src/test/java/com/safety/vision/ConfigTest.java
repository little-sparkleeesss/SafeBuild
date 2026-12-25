package com.safety.vision;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ConfigTest {

    private static Map<String, String> minimalEnv() {
        Map<String, String> env = new HashMap<>();
        env.put("INTERNAL_API_TOKEN", "secret-token");
        return env;
    }

    @Test
    void defaultsMatchRequirementBaseline() {
        Config config = Config.fromEnv(minimalEnv());
        assertEquals("http://platform-server:8080", config.backendInternalUrl());
        assertEquals("secret-token", config.internalApiToken());
        assertEquals("http://ai-inference:5000/v1/infer", config.inferUrl());
        assertEquals(Path.of("/snapshots"), config.snapshotDir());
        assertEquals("/snapshots/", config.snapshotPublicPrefix());
        assertEquals(1.0, config.sampleFps());
        assertEquals(0.60, config.confidenceThreshold());
        assertEquals(3, config.hitsRequired());
        assertEquals(5000, config.confirmWindowMs());
        assertEquals(30000, config.cooldownMs());
        assertEquals(30000, config.cameraRefreshMs());
        assertEquals(10000, config.inferTimeoutMs());
        assertEquals(5000, config.rtmpTimeoutMs());
        assertEquals(1000, config.reconnectMinMs());
        assertEquals(10000, config.reconnectMaxMs());
        assertEquals(5000, config.backendTimeoutMs());
        assertEquals(3, config.callbackMaxRetries());
        assertEquals(500, config.callbackRetryBaseMs());
        assertNull(config.camerasJson());
        assertFalse(config.hasCamerasJson());
        assertEquals(1000L, config.sampleIntervalMs());
    }

    @Test
    void parsesAllOverridesAndNormalizesUrlsAndPrefix() {
        Map<String, String> env = minimalEnv();
        env.put("BACKEND_INTERNAL_URL", "http://backend:9000/");
        env.put("INTERNAL_API_TOKEN", "  tok  ");
        env.put("INFER_URL", "http://flask:5001/v1/infer");
        env.put("SNAPSHOT_DIR", "/tmp/snaps");
        env.put("SNAPSHOT_PUBLIC_PREFIX", "media/snapshots");
        env.put("SAMPLE_FPS", "0.5");
        env.put("CONFIDENCE_THRESHOLD", "0.7");
        env.put("HITS_REQUIRED", "4");
        env.put("CONFIRM_WINDOW_MS", "8000");
        env.put("COOLDOWN_MS", "45000");
        env.put("CAMERA_REFRESH_MS", "15000");
        env.put("INFER_TIMEOUT_MS", "2500");
        env.put("RTMP_TIMEOUT_MS", "4000");
        env.put("RECONNECT_MIN_MS", "200");
        env.put("RECONNECT_MAX_MS", "4000");
        env.put("BACKEND_TIMEOUT_MS", "3000");
        env.put("CALLBACK_MAX_RETRIES", "1");
        env.put("CALLBACK_RETRY_BASE_MS", "100");
        env.put("CAMERAS_JSON", "[{\"id\":\"c1\",\"pullUrl\":\"rtmp://x/live/c1\"}]");

        Config config = Config.fromEnv(env);
        assertEquals("http://backend:9000", config.backendInternalUrl());
        assertEquals("tok", config.internalApiToken());
        assertEquals("http://flask:5001/v1/infer", config.inferUrl());
        assertEquals(Path.of("/tmp/snaps"), config.snapshotDir());
        assertEquals("/media/snapshots/", config.snapshotPublicPrefix());
        assertEquals(0.5, config.sampleFps());
        assertEquals(2000L, config.sampleIntervalMs());
        assertEquals(0.7, config.confidenceThreshold());
        assertEquals(4, config.hitsRequired());
        assertEquals(8000, config.confirmWindowMs());
        assertEquals(45000, config.cooldownMs());
        assertEquals(15000, config.cameraRefreshMs());
        assertEquals(2500, config.inferTimeoutMs());
        assertEquals(4000, config.rtmpTimeoutMs());
        assertEquals(200, config.reconnectMinMs());
        assertEquals(4000, config.reconnectMaxMs());
        assertEquals(3000, config.backendTimeoutMs());
        assertEquals(1, config.callbackMaxRetries());
        assertEquals(100, config.callbackRetryBaseMs());
        assertTrue(config.hasCamerasJson());
        assertEquals("[{\"id\":\"c1\",\"pullUrl\":\"rtmp://x/live/c1\"}]", config.camerasJson());
    }

    @Test
    void blankOptionalValuesFallBackToDefaults() {
        Map<String, String> env = minimalEnv();
        env.put("SAMPLE_FPS", "   ");
        env.put("CAMERAS_JSON", "  ");
        Config config = Config.fromEnv(env);
        assertEquals(1.0, config.sampleFps());
        assertFalse(config.hasCamerasJson());
    }

    @Test
    void tokenIsRequired() {
        assertThrows(IllegalArgumentException.class, () -> Config.fromEnv(Map.of()));
        assertThrows(IllegalArgumentException.class, () -> Config.fromEnv(Map.of("INTERNAL_API_TOKEN", "  ")));
    }

    private static Map<String, String> envWith(String key, String value) {
        Map<String, String> env = minimalEnv();
        env.put(key, value);
        return env;
    }

    private static void assertInvalid(Map<String, String> env) {
        assertThrows(IllegalArgumentException.class, () -> Config.fromEnv(env));
    }

    @Test
    void rejectsInvalidValuesWithVariableName() {
        IllegalArgumentException e1 = assertThrows(IllegalArgumentException.class,
                () -> Config.fromEnv(envWith("SAMPLE_FPS", "abc")));
        assertTrue(e1.getMessage().contains("SAMPLE_FPS"));

        assertInvalid(envWith("SAMPLE_FPS", "0"));
        assertInvalid(envWith("SAMPLE_FPS", "NaN"));
        assertInvalid(envWith("CONFIDENCE_THRESHOLD", "1.5"));
        assertInvalid(envWith("CONFIDENCE_THRESHOLD", "-0.1"));
        assertInvalid(envWith("HITS_REQUIRED", "0"));
        assertInvalid(envWith("HITS_REQUIRED", "x"));
        assertInvalid(envWith("CONFIRM_WINDOW_MS", "0"));
        assertInvalid(envWith("COOLDOWN_MS", "-5"));
        assertInvalid(envWith("CAMERA_REFRESH_MS", "0"));
        assertInvalid(envWith("INFER_TIMEOUT_MS", "0"));
        assertInvalid(envWith("RTMP_TIMEOUT_MS", "0"));
        assertInvalid(envWith("RECONNECT_MIN_MS", "0"));
        assertInvalid(envWith("BACKEND_TIMEOUT_MS", "0"));
        assertInvalid(envWith("CALLBACK_MAX_RETRIES", "-1"));
        assertInvalid(envWith("CALLBACK_RETRY_BASE_MS", "-1"));

        Map<String, String> minAboveMax = minimalEnv();
        minAboveMax.put("RECONNECT_MIN_MS", "5000");
        minAboveMax.put("RECONNECT_MAX_MS", "1000");
        assertInvalid(minAboveMax);
    }

    @Test
    void parsesStaticCamerasJsonInArrayAndEnvelopeShapes() {
        List<CameraInfo> array = CameraListParser.parseStaticOverride(
                "[{\"id\":\"c1\",\"pullUrl\":\"rtmp://rtmp:1935/live/c1\",\"name\":\"Cam 1\"},"
                        + "{\"id\":\"c2\",\"pullUrl\":\"/tmp/video.mp4\",\"pointId\":\"p1\",\"pointName\":\"Gate\"}]");
        assertEquals(2, array.size());
        assertEquals("c1", array.get(0).id());
        assertEquals("rtmp://rtmp:1935/live/c1", array.get(0).pullUrl());
        assertEquals("Cam 1", array.get(0).name());
        assertEquals("/tmp/video.mp4", array.get(1).pullUrl());
        assertEquals("p1", array.get(1).pointId());
        assertEquals("Gate", array.get(1).pointName());

        List<CameraInfo> envelope = CameraListParser.parseStaticOverride(
                "{\"items\":[{\"id\":\"c3\",\"pullUrl\":\"rtmp://rtmp:1935/live/c3\"}],\"total\":1}");
        assertEquals(1, envelope.size());
        assertEquals("c3", envelope.get(0).id());
    }

    @Test
    void rejectsInvalidStaticCamerasJson() {
        assertThrows(IllegalArgumentException.class, () -> CameraListParser.parseStaticOverride("not json"));
        assertThrows(IllegalArgumentException.class, () -> CameraListParser.parseStaticOverride("{}"));
        assertThrows(IllegalArgumentException.class, () -> CameraListParser.parseStaticOverride("[{\"id\":\"c1\"}]"));
        assertThrows(IllegalArgumentException.class,
                () -> CameraListParser.parseStaticOverride("[{\"id\":\"c1\",\"pullUrl\":\"a\"},{\"id\":\"c1\",\"pullUrl\":\"b\"}]"));
    }
}
