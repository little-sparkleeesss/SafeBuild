package com.safety.platform.alarm;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.safety.platform.alarm.mapper.AlarmMapper;
import com.safety.platform.command.CommandDto;
import com.safety.platform.command.CommandService;
import com.safety.platform.common.ApiException;
import com.safety.platform.common.PageResult;
import com.safety.platform.common.Paging;
import com.safety.platform.device.DeviceEntity;
import com.safety.platform.device.mapper.DeviceMapper;
import com.safety.platform.point.MonitoringPointEntity;
import com.safety.platform.point.mapper.MonitoringPointMapper;
import com.safety.platform.ws.MonitorEventPublisher;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class AlarmService {
    public static final String TYPE_DUST = "DUST_EXCEEDED";
    public static final String TYPE_AI = "AI_NO_HELMET";
    private static final Set<String> STATUSES = Set.of("OPEN", "ACKNOWLEDGED", "RESOLVED");
    private static final Set<String> LEVELS = Set.of("WARNING", "CRITICAL");
    private static final Set<String> TYPES = Set.of(TYPE_DUST, TYPE_AI);
    private static final Set<String> SOURCES = Set.of("ENV_THRESHOLD", "AI_VISION");

    private final AlarmMapper alarmMapper;
    private final MonitoringPointMapper pointMapper;
    private final DeviceMapper deviceMapper;
    private final CommandService commandService;
    private final MonitorEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;

    public AlarmService(AlarmMapper alarmMapper, MonitoringPointMapper pointMapper, DeviceMapper deviceMapper,
                        CommandService commandService, MonitorEventPublisher eventPublisher, ObjectMapper objectMapper) {
        this.alarmMapper = alarmMapper;
        this.pointMapper = pointMapper;
        this.deviceMapper = deviceMapper;
        this.commandService = commandService;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
    }

    public PageResult<AlarmDto> list(String level, String type, String source, String status, String pointId,
                                     Long from, Long to, Integer pageParam, Integer sizeParam) {
        validateFilter(level, LEVELS, "级别");
        validateFilter(type, TYPES, "类型");
        validateFilter(source, SOURCES, "来源");
        validateFilter(status, STATUSES, "状态");
        if (from != null && to != null && from > to) throw ApiException.badRequest("from 不能大于 to");
        int page = Paging.page(pageParam);
        int size = Paging.size(sizeParam);
        QueryWrapper<AlarmEntity> countWrapper = buildFilter(level, type, source, status, pointId, from, to);
        long total = alarmMapper.selectCount(countWrapper);
        List<AlarmEntity> rows = alarmMapper.selectList(buildFilter(level, type, source, status, pointId, from, to)
                .orderByDesc("triggered_at").orderByDesc("id")
                .last("LIMIT " + size + " OFFSET " + Paging.offset(page, size)));
        Map<String, String> pointNames = loadPointNames(rows);
        Map<String, String> deviceNames = loadDeviceNames(rows);
        List<AlarmDto> items = rows.stream()
                .map(e -> toDto(e, pointNames.get(e.getPointId()), deviceNames.get(e.getDeviceId()), null))
                .toList();
        return PageResult.of(items, total, page, size);
    }

    public AlarmDto get(String id) {
        AlarmEntity entity = requireAlarm(id);
        return detailDto(entity);
    }

    public AlarmEntity requireAlarm(String id) {
        AlarmEntity entity = alarmMapper.selectById(id);
        if (entity == null) throw ApiException.notFound("报警不存在");
        return entity;
    }

    public AlarmDto acknowledge(String id, String username) {
        AlarmEntity entity = requireAlarm(id);
        if (!"OPEN".equals(entity.getStatus())) {
            throw ApiException.conflict("仅待确认(OPEN)报警可以确认，当前状态: " + entity.getStatus());
        }
        long now = System.currentTimeMillis();
        int updated = alarmMapper.update(null, new UpdateWrapper<AlarmEntity>()
                .eq("id", id).eq("status", "OPEN")
                .set("status", "ACKNOWLEDGED").set("acknowledged_at", now)
                .set("acknowledged_by", username).set("updated_at", now));
        if (updated == 0) throw ApiException.conflict("报警状态已变化，请刷新后重试");
        AlarmEntity updatedEntity = requireAlarm(id);
        AlarmDto dto = detailDto(updatedEntity);
        eventPublisher.publish("ALARM_UPDATED", summary(updatedEntity));
        return dto;
    }

    public AlarmDto resolve(String id, String note, String username) {
        AlarmEntity entity = requireAlarm(id);
        if ("RESOLVED".equals(entity.getStatus())) {
            throw ApiException.conflict("报警已关闭，不能重复操作");
        }
        String cleanNote = note == null ? null : (note.length() > 500 ? note.substring(0, 500) : note);
        long now = System.currentTimeMillis();
        int updated = alarmMapper.update(null, new UpdateWrapper<AlarmEntity>()
                .eq("id", id).in("status", "OPEN", "ACKNOWLEDGED")
                .set("status", "RESOLVED").set("resolved_at", now)
                .set("resolved_by", username).set("resolve_note", cleanNote).set("updated_at", now));
        if (updated == 0) throw ApiException.conflict("报警状态已变化，请刷新后重试");
        AlarmEntity updatedEntity = requireAlarm(id);
        AlarmDto dto = detailDto(updatedEntity);
        eventPublisher.publish("ALARM_UPDATED", summary(updatedEntity));
        return dto;
    }

    public AlarmDto detailDto(AlarmEntity entity) {
        List<CommandDto> commands = new ArrayList<>();
        JsonNode evidence = parseEvidence(entity.getEvidence());
        if (TYPE_DUST.equals(entity.getType()) && evidence != null && evidence.path("commandIds").isArray()) {
            List<String> ids = new ArrayList<>();
            evidence.path("commandIds").forEach(n -> ids.add(n.asText()));
            commands = commandService.listByIds(ids);
        }
        MonitoringPointEntity point = pointMapper.selectById(entity.getPointId());
        DeviceEntity device = deviceMapper.selectById(entity.getDeviceId());
        return toDto(entity, point == null ? null : point.getName(), device == null ? null : device.getName(), commands);
    }

    public AlarmDto summary(AlarmEntity entity) {
        MonitoringPointEntity point = pointMapper.selectById(entity.getPointId());
        DeviceEntity device = deviceMapper.selectById(entity.getDeviceId());
        return toDto(entity, point == null ? null : point.getName(), device == null ? null : device.getName(), null);
    }

    public void publishCreated(AlarmEntity entity) {
        eventPublisher.publish("ALARM_CREATED", summary(entity));
    }

    private AlarmDto toDto(AlarmEntity e, String pointName, String deviceName, List<CommandDto> commands) {
        JsonNode evidence = parseEvidence(e.getEvidence());
        String snapshotUrl = evidence != null && evidence.path("snapshotUrl").isTextual()
                ? evidence.path("snapshotUrl").asText() : null;
        return new AlarmDto(e.getId(), e.getType(), e.getSource(), e.getLevel(), e.getStatus(),
                e.getPointId(), pointName, e.getDeviceId(), deviceName,
                e.getTriggeredAt(), e.getCreatedAt(), e.getAcknowledgedAt(), e.getAcknowledgedBy(),
                e.getResolvedAt(), e.getResolvedBy(), e.getResolveNote(), evidence, snapshotUrl, commands);
    }

    private JsonNode parseEvidence(String evidence) {
        if (evidence == null) return null;
        try {
            return objectMapper.readTree(evidence);
        } catch (Exception ex) {
            return null;
        }
    }

    private QueryWrapper<AlarmEntity> buildFilter(String level, String type, String source, String status,
                                                   String pointId, Long from, Long to) {
        QueryWrapper<AlarmEntity> wrapper = new QueryWrapper<>();
        if (notBlank(level)) wrapper.eq("level", level);
        if (notBlank(type)) wrapper.eq("type", type);
        if (notBlank(source)) wrapper.eq("source", source);
        if (notBlank(status)) wrapper.eq("status", status);
        if (notBlank(pointId)) wrapper.eq("point_id", pointId);
        if (from != null) wrapper.ge("triggered_at", from);
        if (to != null) wrapper.le("triggered_at", to);
        return wrapper;
    }

    private void validateFilter(String value, Set<String> allowed, String label) {
        if (notBlank(value) && !allowed.contains(value)) {
            throw ApiException.badRequest("非法" + label + "筛选值: " + value);
        }
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private Map<String, String> loadPointNames(List<AlarmEntity> alarms) {
        Map<String, String> names = new HashMap<>();
        Set<String> ids = new java.util.HashSet<>();
        for (AlarmEntity a : alarms) ids.add(a.getPointId());
        if (ids.isEmpty()) return names;
        for (MonitoringPointEntity p : pointMapper.selectBatchIds(ids)) names.put(p.getId(), p.getName());
        return names;
    }

    private Map<String, String> loadDeviceNames(List<AlarmEntity> alarms) {
        Map<String, String> names = new HashMap<>();
        Set<String> ids = new java.util.HashSet<>();
        for (AlarmEntity a : alarms) ids.add(a.getDeviceId());
        if (ids.isEmpty()) return names;
        for (DeviceEntity d : deviceMapper.selectBatchIds(ids)) names.put(d.getId(), d.getName());
        return names;
    }
}
