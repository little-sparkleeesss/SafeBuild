package com.safety.platform.alarm;

import com.fasterxml.jackson.databind.JsonNode;
import com.safety.platform.command.CommandDto;

import java.util.List;

public record AlarmDto(String id, String type, String source, String level, String status,
                       String pointId, String pointName, String deviceId, String deviceName,
                       Long triggeredAt, Long createdAt,
                       Long acknowledgedAt, String acknowledgedBy,
                       Long resolvedAt, String resolvedBy, String resolveNote,
                       JsonNode evidence, String snapshotUrl, List<CommandDto> commands) {
}
