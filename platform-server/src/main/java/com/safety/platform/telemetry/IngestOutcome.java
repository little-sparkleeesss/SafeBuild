package com.safety.platform.telemetry;

import com.safety.platform.alarm.AlarmEntity;
import com.safety.platform.command.SprayCommandEntity;

import java.util.List;

public record IngestOutcome(boolean duplicate, TelemetryEntity telemetry, AlarmEntity createdAlarm,
                            List<SprayCommandEntity> createdCommands) {
}
