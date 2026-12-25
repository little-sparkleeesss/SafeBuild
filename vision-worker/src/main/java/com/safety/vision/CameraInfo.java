package com.safety.vision;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Camera entry returned by GET /internal/v1/cameras ("items" element) and accepted in
 * CAMERAS_JSON. {@code pullUrl} is the internal RTMP URL without stream key.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CameraInfo(String id, String name, String pointId, String pointName, String pullUrl) {
}
