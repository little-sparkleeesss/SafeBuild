package com.safety.platform.telemetry;

import com.safety.platform.alarm.AlarmService;
import com.safety.platform.command.CommandDispatcher;
import com.safety.platform.command.SprayCommandEntity;
import com.safety.platform.device.DeviceService;
import com.safety.platform.ws.MonitorEventPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

@Service
public class IngestionService {
    private static final Logger log = LoggerFactory.getLogger(IngestionService.class);
    private final TelemetryProcessor processor;
    private final TelemetryCacheService cacheService;
    private final DeviceService deviceService;
    private final AlarmService alarmService;
    private final CommandDispatcher commandDispatcher;
    private final MonitorEventPublisher eventPublisher;

    public IngestionService(TelemetryProcessor processor, TelemetryCacheService cacheService,
                            DeviceService deviceService, AlarmService alarmService,
                            CommandDispatcher commandDispatcher, MonitorEventPublisher eventPublisher) {
        this.processor = processor;
        this.cacheService = cacheService;
        this.deviceService = deviceService;
        this.alarmService = alarmService;
        this.commandDispatcher = commandDispatcher;
        this.eventPublisher = eventPublisher;
    }

    public IngestOutcome ingest(String deviceId, String pointId, String requestId, long seq, long ts,
                                TelemetryMetrics metrics) {
        long receivedAt = System.currentTimeMillis();
        IngestOutcome outcome;
        try {
            outcome = processor.process(deviceId, pointId, requestId, seq, ts, receivedAt, metrics);
        } catch (DuplicateKeyException ex) {
            log.debug("Duplicate telemetry request ignored: device={} requestId={}", deviceId, requestId);
            return new IngestOutcome(true, null, null, java.util.List.of());
        }
        if (outcome.duplicate()) {
            return outcome;
        }
        LatestTelemetryDto latest = LatestTelemetryDto.from(outcome.telemetry());
        cacheService.cacheLatest(latest);
        deviceService.touchLastActive(deviceId, receivedAt);
        eventPublisher.publish("TELEMETRY_UPDATED", latest);
        if (outcome.createdAlarm() != null) {
            eventPublisher.publish("ALARM_CREATED", alarmService.summary(outcome.createdAlarm()));
            for (SprayCommandEntity command : outcome.createdCommands()) {
                try {
                    commandDispatcher.dispatch(command.getId());
                } catch (Exception ex) {
                    log.error("Failed to dispatch auto command {}", command.getId(), ex);
                }
            }
        }
        return outcome;
    }
}
