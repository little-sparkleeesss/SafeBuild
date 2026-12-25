package com.safety.vision;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;

/** Response envelope of GET /internal/v1/cameras: {"items":[...],"total":n}. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record CameraListResponse(List<CameraInfo> items, Integer total) {
}
