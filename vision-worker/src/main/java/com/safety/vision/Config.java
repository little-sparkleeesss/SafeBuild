package com.safety.vision;

import java.nio.file.Path;
import java.util.Map;

/**
 * Worker configuration from environment variables. Defaults follow REQUIREMENTS.md
 * section 3.5 and Appendix A. INTERNAL_API_TOKEN is mandatory.
 */
public record Config(
        String backendInternalUrl,
        String internalApiToken,
        String inferUrl,
        Path snapshotDir,
        String snapshotPublicPrefix,
        double sampleFps,
        double confidenceThreshold,
        int hitsRequired,
        long confirmWindowMs,
        long cooldownMs,
        long cameraRefreshMs,
        long inferTimeoutMs,
        long rtmpTimeoutMs,
        long reconnectMinMs,
        long reconnectMaxMs,
        long backendTimeoutMs,
        int callbackMaxRetries,
        long callbackRetryBaseMs,
        String camerasJson) {

    public static final String DEFAULT_BACKEND_INTERNAL_URL = "http://platform-server:8080";
    public static final String DEFAULT_INFER_URL = "http://ai-inference:5000/v1/infer";
    public static final String DEFAULT_SNAPSHOT_DIR = "/snapshots";
    public static final String DEFAULT_SNAPSHOT_PUBLIC_PREFIX = "/snapshots/";

    public Config {
        if (internalApiToken == null || internalApiToken.isBlank()) {
            throw new IllegalArgumentException("INTERNAL_API_TOKEN is required");
        }
        if (backendInternalUrl == null || backendInternalUrl.isBlank()) {
            throw new IllegalArgumentException("BACKEND_INTERNAL_URL must not be blank");
        }
        backendInternalUrl = stripTrailingSlash(backendInternalUrl.trim());
        if (inferUrl == null || inferUrl.isBlank()) {
            throw new IllegalArgumentException("INFER_URL must not be blank");
        }
        inferUrl = inferUrl.trim();
        if (snapshotDir == null) {
            throw new IllegalArgumentException("SNAPSHOT_DIR must not be null");
        }
        if (snapshotPublicPrefix == null || snapshotPublicPrefix.isBlank()) {
            throw new IllegalArgumentException("SNAPSHOT_PUBLIC_PREFIX must not be blank");
        }
        snapshotPublicPrefix = normalizePublicPrefix(snapshotPublicPrefix);
        if (!(sampleFps > 0) || !Double.isFinite(sampleFps)) {
            throw new IllegalArgumentException("SAMPLE_FPS must be > 0");
        }
        if (!(confidenceThreshold >= 0.0 && confidenceThreshold <= 1.0)) {
            throw new IllegalArgumentException("CONFIDENCE_THRESHOLD must be between 0 and 1");
        }
        if (hitsRequired < 1) {
            throw new IllegalArgumentException("HITS_REQUIRED must be >= 1");
        }
        if (confirmWindowMs <= 0) {
            throw new IllegalArgumentException("CONFIRM_WINDOW_MS must be > 0");
        }
        if (cooldownMs < 0) {
            throw new IllegalArgumentException("COOLDOWN_MS must be >= 0");
        }
        if (cameraRefreshMs <= 0) {
            throw new IllegalArgumentException("CAMERA_REFRESH_MS must be > 0");
        }
        if (inferTimeoutMs <= 0) {
            throw new IllegalArgumentException("INFER_TIMEOUT_MS must be > 0");
        }
        if (rtmpTimeoutMs <= 0) {
            throw new IllegalArgumentException("RTMP_TIMEOUT_MS must be > 0");
        }
        if (reconnectMinMs <= 0) {
            throw new IllegalArgumentException("RECONNECT_MIN_MS must be > 0");
        }
        if (reconnectMaxMs < reconnectMinMs) {
            throw new IllegalArgumentException("RECONNECT_MAX_MS must be >= RECONNECT_MIN_MS");
        }
        if (backendTimeoutMs <= 0) {
            throw new IllegalArgumentException("BACKEND_TIMEOUT_MS must be > 0");
        }
        if (callbackMaxRetries < 0) {
            throw new IllegalArgumentException("CALLBACK_MAX_RETRIES must be >= 0");
        }
        if (callbackRetryBaseMs < 0) {
            throw new IllegalArgumentException("CALLBACK_RETRY_BASE_MS must be >= 0");
        }
    }

    public static Config fromEnv() {
        return fromEnv(System.getenv());
    }

    public static Config fromEnv(Map<String, String> env) {
        String token = env.get("INTERNAL_API_TOKEN");
        if (token == null || token.isBlank()) {
            throw new IllegalArgumentException("INTERNAL_API_TOKEN is required");
        }
        String camerasJson = env.get("CAMERAS_JSON");
        if (camerasJson != null && camerasJson.isBlank()) {
            camerasJson = null;
        }
        return new Config(
                str(env, "BACKEND_INTERNAL_URL", DEFAULT_BACKEND_INTERNAL_URL),
                token.trim(),
                str(env, "INFER_URL", DEFAULT_INFER_URL),
                Path.of(str(env, "SNAPSHOT_DIR", DEFAULT_SNAPSHOT_DIR)),
                str(env, "SNAPSHOT_PUBLIC_PREFIX", DEFAULT_SNAPSHOT_PUBLIC_PREFIX),
                dbl(env, "SAMPLE_FPS", 1.0),
                dbl(env, "CONFIDENCE_THRESHOLD", 0.60),
                integer(env, "HITS_REQUIRED", 3),
                lng(env, "CONFIRM_WINDOW_MS", 5000),
                lng(env, "COOLDOWN_MS", 30000),
                lng(env, "CAMERA_REFRESH_MS", 30000),
                lng(env, "INFER_TIMEOUT_MS", 10000),
                lng(env, "RTMP_TIMEOUT_MS", 5000),
                lng(env, "RECONNECT_MIN_MS", 1000),
                lng(env, "RECONNECT_MAX_MS", 10000),
                lng(env, "BACKEND_TIMEOUT_MS", 5000),
                integer(env, "CALLBACK_MAX_RETRIES", 3),
                lng(env, "CALLBACK_RETRY_BASE_MS", 500),
                camerasJson == null ? null : camerasJson.trim());
    }

    public boolean hasCamerasJson() {
        return camerasJson != null && !camerasJson.isBlank();
    }

    /** Sampling interval in milliseconds derived from SAMPLE_FPS (at least 1 ms). */
    public long sampleIntervalMs() {
        return Math.max(1L, Math.round(1000.0 / sampleFps));
    }

    static String normalizePublicPrefix(String prefix) {
        String p = prefix.trim();
        if (!p.startsWith("/")) {
            p = "/" + p;
        }
        if (!p.endsWith("/")) {
            p = p + "/";
        }
        return p;
    }

    private static String stripTrailingSlash(String url) {
        String u = url;
        while (u.length() > 1 && u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        return u;
    }

    private static String str(Map<String, String> env, String key, String def) {
        String v = env.get(key);
        return v == null || v.isBlank() ? def : v.trim();
    }

    private static long lng(Map<String, String> env, String key, long def) {
        String v = env.get(key);
        if (v == null || v.isBlank()) {
            return def;
        }
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid " + key + ": expected integer but got '" + v.trim() + "'");
        }
    }

    private static int integer(Map<String, String> env, String key, int def) {
        String v = env.get(key);
        if (v == null || v.isBlank()) {
            return def;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid " + key + ": expected integer but got '" + v.trim() + "'");
        }
    }

    private static double dbl(Map<String, String> env, String key, double def) {
        String v = env.get(key);
        if (v == null || v.isBlank()) {
            return def;
        }
        try {
            double d = Double.parseDouble(v.trim());
            if (!Double.isFinite(d)) {
                throw new IllegalArgumentException("Invalid " + key + ": expected finite number but got '" + v.trim() + "'");
            }
            return d;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid " + key + ": expected number but got '" + v.trim() + "'");
        }
    }
}
