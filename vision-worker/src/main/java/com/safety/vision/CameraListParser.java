package com.safety.vision;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Parsing and validation for camera lists (backend response and CAMERAS_JSON override). */
public final class CameraListParser {
    private CameraListParser() {
    }

    /**
     * Parses the CAMERAS_JSON override. Accepts either a JSON array of camera objects or an
     * object with an {@code items} array (same shape as GET /internal/v1/cameras).
     */
    public static List<CameraInfo> parseStaticOverride(String json) {
        if (json == null || json.isBlank()) {
            throw new IllegalArgumentException("CAMERAS_JSON is blank");
        }
        String trimmed = json.trim();
        List<CameraInfo> raw;
        try {
            if (trimmed.startsWith("[")) {
                raw = Json.MAPPER.readValue(trimmed, new TypeReference<List<CameraInfo>>() { });
            } else {
                CameraListResponse response = Json.MAPPER.readValue(trimmed, CameraListResponse.class);
                raw = response == null ? null : response.items();
            }
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid CAMERAS_JSON: " + e.getOriginalMessage(), e);
        }
        if (raw == null) {
            throw new IllegalArgumentException("Invalid CAMERAS_JSON: missing items array");
        }
        return validate(raw, true);
    }

    /**
     * Validates camera entries. In strict mode (static override) any invalid entry or duplicate
     * id fails; in lenient mode (backend response) bad entries are skipped with a warning while
     * valid cameras keep running.
     */
    public static List<CameraInfo> validate(List<CameraInfo> raw, boolean strict) {
        List<CameraInfo> result = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        for (int i = 0; i < raw.size(); i++) {
            CameraInfo camera = raw.get(i);
            if (camera == null || camera.id() == null || camera.id().isBlank()
                    || camera.pullUrl() == null || camera.pullUrl().isBlank()) {
                if (strict) {
                    throw new IllegalArgumentException("Invalid CAMERAS_JSON entry at index " + i + ": id and pullUrl are required");
                }
                Log.warn("camera list entry at index " + i + " skipped: missing id or pullUrl");
                continue;
            }
            if (!seenIds.add(camera.id())) {
                if (strict) {
                    throw new IllegalArgumentException("Invalid CAMERAS_JSON: duplicate camera id '" + camera.id() + "'");
                }
                Log.warn("camera list duplicate entry id=" + camera.id() + " skipped");
                continue;
            }
            result.add(camera);
        }
        return result;
    }
}
