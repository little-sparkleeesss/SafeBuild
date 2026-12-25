package com.safety.platform.telemetry;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.safety.platform.alarm.AlarmEntity;
import com.safety.platform.alarm.AlarmService;
import com.safety.platform.alarm.DustRuleEvaluator;
import com.safety.platform.alarm.DustStateEntity;
import com.safety.platform.alarm.mapper.AlarmMapper;
import com.safety.platform.alarm.mapper.DustStateMapper;
import com.safety.platform.command.SprayCommandEntity;
import com.safety.platform.command.mapper.SprayCommandMapper;
import com.safety.platform.config.AppProperties;
import com.safety.platform.device.DeviceEntity;
import com.safety.platform.device.DeviceService;
import com.safety.platform.device.mapper.DeviceMapper;
import com.safety.platform.point.mapper.MonitoringPointMapper;
import com.safety.platform.telemetry.mapper.TelemetryMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

@Service
public class TelemetryProcessor {
    private final TelemetryMapper telemetryMapper;
    private final MonitoringPointMapper pointMapper;
    private final DustStateMapper dustStateMapper;
    private final AlarmMapper alarmMapper;
    private final DeviceMapper deviceMapper;
    private final SprayCommandMapper commandMapper;
    private final ObjectMapper objectMapper;
    private final AppProperties properties;

    public TelemetryProcessor(TelemetryMapper telemetryMapper, MonitoringPointMapper pointMapper,
                              DustStateMapper dustStateMapper, AlarmMapper alarmMapper, DeviceMapper deviceMapper,
                              SprayCommandMapper commandMapper, ObjectMapper objectMapper, AppProperties properties) {
        this.telemetryMapper = telemetryMapper;
        this.pointMapper = pointMapper;
        this.dustStateMapper = dustStateMapper;
        this.alarmMapper = alarmMapper;
        this.deviceMapper = deviceMapper;
        this.commandMapper = commandMapper;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public IngestOutcome process(String deviceId, String pointId, String requestId, long seq, long ts,
                                 long receivedAt, TelemetryMetrics metrics) {
        if (findExisting(deviceId, requestId) != null) {
            return new IngestOutcome(true, null, null, List.of());
        }
        pointMapper.lockById(pointId);
        if (findExisting(deviceId, requestId) != null) {
            return new IngestOutcome(true, null, null, List.of());
        }

        TelemetryEntity telemetry = new TelemetryEntity();
        telemetry.setDeviceId(deviceId);
        telemetry.setPointId(pointId);
        telemetry.setRequestId(requestId);
        telemetry.setSeqNo(seq);
        telemetry.setTs(ts);
        telemetry.setReceivedAt(receivedAt);
        telemetry.setPm10(metrics.pm10());
        telemetry.setNoise(metrics.noise());
        telemetry.setTemperature(metrics.temperature());
        telemetry.setHumidity(metrics.humidity());
        telemetry.setWindSpeed(metrics.windSpeed());
        telemetryMapper.insert(telemetry);

        AlarmEntity newAlarm = null;
        List<SprayCommandEntity> newCommands = new ArrayList<>();

        DustStateEntity state = dustStateMapper.selectForUpdate(pointId);
        if (state == null) {
            state = new DustStateEntity();
            state.setPointId(pointId);
            state.setStreak(0);
            state.setUpdatedAt(receivedAt);
            dustStateMapper.insert(state);
        }
        AppProperties.Alarm cfg = properties.getAlarm();
        boolean active = alarmMapper.selectCount(new QueryWrapper<AlarmEntity>()
                .eq("point_id", pointId).eq("type", AlarmService.TYPE_DUST)
                .in("status", "OPEN", "ACKNOWLEDGED")) > 0;
        DustRuleEvaluator.Decision decision = DustRuleEvaluator.evaluate(
                state.getStreak() == null ? 0 : state.getStreak(),
                state.getLastAlarmCreatedAt(), active,
                metrics.pm10(), cfg.getPm10Threshold(), cfg.getConsecutiveCount(),
                receivedAt, cfg.getCooldownSeconds() * 1000L);
        state.setStreak(decision.streak());
        boolean triggered = decision.createAlarm();
        if (triggered) {
            state.setLastAlarmCreatedAt(receivedAt);
        }
        state.setUpdatedAt(receivedAt);
        dustStateMapper.updateById(state);

        if (triggered) {
            newAlarm = new AlarmEntity();
            String alarmId = UUID.randomUUID().toString();
            newAlarm.setId(alarmId);
            newAlarm.setType(AlarmService.TYPE_DUST);
            newAlarm.setSource("ENV_THRESHOLD");
            newAlarm.setLevel("WARNING");
            newAlarm.setStatus("OPEN");
            newAlarm.setPointId(pointId);
            newAlarm.setDeviceId(deviceId);
            newAlarm.setTriggeredAt(receivedAt);
            newAlarm.setCreatedAt(receivedAt);
            newAlarm.setUpdatedAt(receivedAt);

            List<DeviceEntity> sprinklers = deviceMapper.selectList(new QueryWrapper<DeviceEntity>()
                    .eq("deleted", 0).eq("point_id", pointId).eq("type", DeviceService.TYPE_SPRINKLER)
                    .eq("enabled", true).orderByAsc("created_at"));
            for (DeviceEntity sprinkler : sprinklers) {
                SprayCommandEntity command = new SprayCommandEntity();
                command.setId(UUID.randomUUID().toString());
                command.setDeviceId(sprinkler.getId());
                command.setAction("SPRAY_ON");
                command.setDurationSec(properties.getCommand().getDefaultSpraySeconds());
                command.setSource("AUTO");
                command.setAlarmId(alarmId);
                command.setStatus("PENDING");
                command.setCreatedAt(receivedAt);
                command.setUpdatedAt(receivedAt);
                newCommands.add(command);
            }

            List<TelemetryEntity> recent = telemetryMapper.selectList(new QueryWrapper<TelemetryEntity>()
                    .eq("point_id", pointId).orderByDesc("id").last("LIMIT " + cfg.getConsecutiveCount()));
            Collections.reverse(recent);
            ObjectNode evidence = objectMapper.createObjectNode();
            evidence.put("threshold", cfg.getPm10Threshold());
            evidence.put("consecutiveCount", cfg.getConsecutiveCount());
            evidence.put("pm10", metrics.pm10());
            ArrayNode samples = evidence.putArray("samples");
            for (TelemetryEntity sample : recent) {
                ObjectNode s = samples.addObject();
                s.put("deviceId", sample.getDeviceId());
                s.put("ts", sample.getTs());
                s.put("receivedAt", sample.getReceivedAt());
                s.put("pm10", sample.getPm10());
            }
            ArrayNode commandIds = evidence.putArray("commandIds");
            for (SprayCommandEntity command : newCommands) commandIds.add(command.getId());
            newAlarm.setEvidence(writeJson(evidence));
            alarmMapper.insert(newAlarm);
            for (SprayCommandEntity command : newCommands) commandMapper.insert(command);
        }
        return new IngestOutcome(false, telemetry, newAlarm, newCommands);
    }

    private TelemetryEntity findExisting(String deviceId, String requestId) {
        return telemetryMapper.selectOne(new QueryWrapper<TelemetryEntity>()
                .eq("device_id", deviceId).eq("request_id", requestId));
    }

    private String writeJson(ObjectNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize alarm evidence", ex);
        }
    }
}
