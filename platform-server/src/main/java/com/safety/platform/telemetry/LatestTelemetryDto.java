package com.safety.platform.telemetry;

public record LatestTelemetryDto(String pointId, String deviceId, long ts, long receivedAt,
                                 TelemetryMetrics metrics) {
    public static LatestTelemetryDto from(TelemetryEntity e) {
        return new LatestTelemetryDto(e.getPointId(), e.getDeviceId(), e.getTs(), e.getReceivedAt(),
                TelemetryMetrics.from(e));
    }
}
