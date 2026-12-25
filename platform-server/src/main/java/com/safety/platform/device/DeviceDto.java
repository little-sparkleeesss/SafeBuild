package com.safety.platform.device;

public record DeviceDto(String id, String name, String type, String pointId, String pointName,
                       boolean enabled, String status, Long lastActiveAt,
                       String actuatorState, Long actuatorStateAt, long createdAt, long updatedAt) {
}
