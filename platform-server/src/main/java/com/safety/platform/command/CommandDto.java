package com.safety.platform.command;

public record CommandDto(String id, String deviceId, String deviceName, String pointId,
                        String action, Integer durationSec, String source, String alarmId,
                        String status, String failureReason,
                        Long createdAt, Long sentAt, Long ackedAt, Long finishedAt, Long updatedAt) {
}
