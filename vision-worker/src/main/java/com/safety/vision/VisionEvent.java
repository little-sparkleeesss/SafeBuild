package com.safety.vision;

/**
 * Payload posted to backend POST /internal/v1/vision-events.
 * Field names and order match docs/API_CONTRACT.md section 11:
 * eventId, cameraId, ts, type, confidence, bbox, snapshotUrl.
 */
public record VisionEvent(
        String eventId,
        String cameraId,
        long ts,
        String type,
        double confidence,
        int[] bbox,
        String snapshotUrl) {
}
