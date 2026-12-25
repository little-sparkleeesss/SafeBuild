package com.safety.platform.device;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.safety.platform.camera.CameraControlClient;
import com.safety.platform.common.ApiException;
import com.safety.platform.common.PageResult;
import com.safety.platform.common.Paging;
import com.safety.platform.device.mapper.DeviceMapper;
import com.safety.platform.netty.DeviceSessionRegistry;
import com.safety.platform.point.MonitoringPointEntity;
import com.safety.platform.point.mapper.MonitoringPointMapper;
import com.safety.platform.telemetry.TelemetryCacheService;
import com.safety.platform.ws.MonitorEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class DeviceService {
    public static final String TYPE_ENV_SENSOR = "ENV_SENSOR";
    public static final String TYPE_SPRINKLER = "SPRINKLER";
    public static final String TYPE_CAMERA = "CAMERA";
    public static final String STATUS_ONLINE = "ONLINE";
    public static final String STATUS_OFFLINE = "OFFLINE";
    public static final String STATUS_DISABLED = "DISABLED";
    public static final String ACTUATOR_IDLE = "IDLE";
    public static final String ACTUATOR_SPRAYING = "SPRAYING";
    private static final Set<String> TYPES = Set.of(TYPE_ENV_SENSOR, TYPE_SPRINKLER, TYPE_CAMERA);

    private final DeviceMapper deviceMapper;
    private final MonitoringPointMapper pointMapper;
    private final PasswordEncoder passwordEncoder;
    private final DeviceSessionRegistry sessionRegistry;
    private final CameraControlClient cameraControlClient;
    private final MonitorEventPublisher eventPublisher;
    private final TelemetryCacheService cacheService;
    private final SecureRandom secureRandom = new SecureRandom();

    public DeviceService(DeviceMapper deviceMapper, MonitoringPointMapper pointMapper,
                         PasswordEncoder passwordEncoder, DeviceSessionRegistry sessionRegistry,
                         CameraControlClient cameraControlClient, MonitorEventPublisher eventPublisher,
                         TelemetryCacheService cacheService) {
        this.deviceMapper = deviceMapper;
        this.pointMapper = pointMapper;
        this.passwordEncoder = passwordEncoder;
        this.sessionRegistry = sessionRegistry;
        this.cameraControlClient = cameraControlClient;
        this.eventPublisher = eventPublisher;
        this.cacheService = cacheService;
    }

    public PageResult<DeviceDto> list(String pointId, String type, Boolean enabled, String status,
                                      Integer pageParam, Integer sizeParam) {
        int page = Paging.page(pageParam);
        int size = Paging.size(sizeParam);
        long total = deviceMapper.selectCount(buildFilter(pointId, type, enabled, status));
        List<DeviceEntity> rows = deviceMapper.selectList(buildFilter(pointId, type, enabled, status)
                .orderByDesc("created_at").last("LIMIT " + size + " OFFSET " + Paging.offset(page, size)));
        Map<String, String> pointNames = loadPointNames(rows);
        List<DeviceDto> items = rows.stream().map(e -> toDto(e, pointNames.get(e.getPointId()))).toList();
        return PageResult.of(items, total, page, size);
    }

    public List<DeviceDto> listAll() {
        List<DeviceEntity> rows = deviceMapper.selectList(new QueryWrapper<DeviceEntity>()
                .eq("deleted", 0).orderByAsc("created_at"));
        Map<String, String> pointNames = loadPointNames(rows);
        return rows.stream().map(e -> toDto(e, pointNames.get(e.getPointId()))).toList();
    }

    public List<DeviceDto> listByPoint(String pointId) {
        List<DeviceEntity> rows = deviceMapper.selectList(new QueryWrapper<DeviceEntity>()
                .eq("deleted", 0).eq("point_id", pointId).orderByAsc("created_at"));
        Map<String, String> pointNames = loadPointNames(rows);
        return rows.stream().map(e -> toDto(e, pointNames.get(e.getPointId()))).toList();
    }

    public DeviceDto get(String id) {
        DeviceEntity entity = requireDevice(id);
        MonitoringPointEntity point = pointMapper.selectById(entity.getPointId());
        return toDto(entity, point == null ? null : point.getName());
    }

    public DeviceEntity requireDevice(String id) {
        DeviceEntity entity = deviceMapper.selectById(id);
        if (entity == null || Integer.valueOf(1).equals(entity.getDeleted())) {
            throw ApiException.notFound("设备不存在");
        }
        return entity;
    }

    public DeviceEntity findEntity(String id) {
        DeviceEntity entity = deviceMapper.selectById(id);
        if (entity == null || Integer.valueOf(1).equals(entity.getDeleted())) return null;
        return entity;
    }

    public DeviceEntity findForAuth(String id) {
        DeviceEntity entity = findEntity(id);
        if (entity == null || !Boolean.TRUE.equals(entity.getEnabled())) return null;
        return entity;
    }

    public boolean verifyTcpSecret(String deviceId, String secret) {
        DeviceEntity entity = findForAuth(deviceId);
        if (entity == null || secret == null) return false;
        if (!TYPE_ENV_SENSOR.equals(entity.getType()) && !TYPE_SPRINKLER.equals(entity.getType())) return false;
        return entity.getSecretHash() != null && passwordEncoder.matches(secret, entity.getSecretHash());
    }

    public boolean verifyStreamKey(String cameraId, String key) {
        DeviceEntity entity = findForAuth(cameraId);
        if (entity == null || key == null || !TYPE_CAMERA.equals(entity.getType())) return false;
        return entity.getSecretHash() != null && passwordEncoder.matches(key, entity.getSecretHash());
    }

    @Transactional
    public Map<String, Object> create(String name, String type, String pointId, Boolean enabled) {
        String cleanName = validateName(name);
        if (type == null || !TYPES.contains(type)) {
            throw ApiException.badRequest("设备类型必须是 ENV_SENSOR、SPRINKLER 或 CAMERA");
        }
        requirePoint(pointId);
        long now = System.currentTimeMillis();
        DeviceEntity entity = new DeviceEntity();
        entity.setId(UUID.randomUUID().toString());
        entity.setName(cleanName);
        entity.setType(type);
        entity.setPointId(pointId);
        entity.setEnabled(enabled == null || enabled);
        entity.setRuntimeStatus(STATUS_OFFLINE);
        String secret = generateSecret();
        entity.setSecretHash(passwordEncoder.encode(secret));
        entity.setDeleted(0);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        deviceMapper.insert(entity);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("device", get(entity.getId()));
        if (TYPE_CAMERA.equals(type)) {
            result.put("streamKey", secret);
        } else {
            result.put("secret", secret);
        }
        broadcastStatus(entity);
        return result;
    }

    @Transactional
    public DeviceDto update(String id, String name, String pointId, Boolean enabled) {
        DeviceEntity entity = requireDevice(id);
        UpdateWrapper<DeviceEntity> update = new UpdateWrapper<DeviceEntity>().eq("id", id).eq("deleted", 0);
        boolean changed = false;
        if (name != null) {
            update.set("name", validateName(name));
            changed = true;
        }
        if (pointId != null) {
            requirePoint(pointId);
            update.set("point_id", pointId);
            changed = true;
        }
        boolean disabling = false;
        if (enabled != null && !enabled.equals(entity.getEnabled())) {
            update.set("enabled", enabled);
            if (!enabled) {
                update.set("runtime_status", STATUS_OFFLINE);
                disabling = true;
            } else {
                update.set("runtime_status", STATUS_OFFLINE);
            }
            changed = true;
        }
        if (changed) {
            update.set("updated_at", System.currentTimeMillis());
            deviceMapper.update(null, update);
        }
        if (disabling) {
            sessionRegistry.closeConnection(id);
            if (TYPE_CAMERA.equals(entity.getType())) {
                cameraControlClient.dropPublisher(id);
            }
        }
        DeviceEntity updated = requireDevice(id);
        broadcastStatus(updated);
        return get(id);
    }

    @Transactional
    public void delete(String id) {
        DeviceEntity entity = requireDevice(id);
        UpdateWrapper<DeviceEntity> update = new UpdateWrapper<DeviceEntity>()
                .eq("id", id).eq("deleted", 0)
                .set("deleted", 1).set("enabled", false)
                .set("runtime_status", STATUS_OFFLINE)
                .set("updated_at", System.currentTimeMillis());
        deviceMapper.update(null, update);
        sessionRegistry.closeConnection(id);
        if (TYPE_CAMERA.equals(entity.getType())) {
            cameraControlClient.dropPublisher(id);
        }
    }

    @Transactional
    public Map<String, Object> resetCredentials(String id) {
        DeviceEntity entity = requireDevice(id);
        String secret = generateSecret();
        UpdateWrapper<DeviceEntity> update = new UpdateWrapper<DeviceEntity>()
                .eq("id", id).eq("deleted", 0)
                .set("secret_hash", passwordEncoder.encode(secret))
                .set("runtime_status", STATUS_OFFLINE)
                .set("updated_at", System.currentTimeMillis());
        deviceMapper.update(null, update);
        sessionRegistry.closeConnection(id);
        if (TYPE_CAMERA.equals(entity.getType())) {
            cameraControlClient.dropPublisher(id);
        }
        DeviceEntity updated = requireDevice(id);
        broadcastStatus(updated);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("device", get(id));
        if (TYPE_CAMERA.equals(updated.getType())) {
            result.put("streamKey", secret);
        } else {
            result.put("secret", secret);
        }
        return result;
    }

    public void updateRuntimeStatus(String deviceId, String runtimeStatus) {
        DeviceEntity entity = findEntity(deviceId);
        if (entity == null || !Boolean.TRUE.equals(entity.getEnabled())) return;
        String current = normalizeRuntime(entity.getRuntimeStatus());
        long now = System.currentTimeMillis();
        UpdateWrapper<DeviceEntity> update = new UpdateWrapper<DeviceEntity>()
                .eq("id", deviceId).eq("deleted", 0).eq("enabled", true)
                .set("runtime_status", runtimeStatus).set("updated_at", now);
        if (STATUS_ONLINE.equals(runtimeStatus)) {
            update.set("last_active_at", now);
        }
        boolean statusChanged = !runtimeStatus.equals(current);
        if (!statusChanged && !STATUS_ONLINE.equals(runtimeStatus)) return;
        deviceMapper.update(null, update);
        entity.setRuntimeStatus(runtimeStatus);
        if (STATUS_ONLINE.equals(runtimeStatus)) entity.setLastActiveAt(now);
        entity.setUpdatedAt(now);
        cacheService.cacheStatus(deviceId, runtimeStatus);
        broadcastStatus(entity);
    }

    public void touchLastActive(String deviceId, long at) {
        deviceMapper.update(null, new UpdateWrapper<DeviceEntity>()
                .eq("id", deviceId).set("last_active_at", at));
    }

    public void updateActuatorState(String deviceId, String state, long at) {
        DeviceEntity entity = findEntity(deviceId);
        if (entity == null || !TYPE_SPRINKLER.equals(entity.getType())) return;
        if (!ACTUATOR_IDLE.equals(state) && !ACTUATOR_SPRAYING.equals(state)) return;
        deviceMapper.update(null, new UpdateWrapper<DeviceEntity>()
                .eq("id", deviceId).eq("deleted", 0)
                .set("actuator_state", state)
                .set("actuator_state_at", at)
                .set("last_active_at", at)
                .set("updated_at", at));
        cacheService.cacheActuator(deviceId, state);
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("deviceId", deviceId);
        event.put("pointId", entity.getPointId());
        event.put("state", state);
        event.put("at", at);
        eventPublisher.publish("ACTUATOR_STATE_CHANGED", event);
    }

    public String generateSecret() {
        byte[] bytes = new byte[24];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public DeviceDto toDto(DeviceEntity e, String pointName) {
        String status = !Boolean.TRUE.equals(e.getEnabled()) ? STATUS_DISABLED : normalizeRuntime(e.getRuntimeStatus());
        return new DeviceDto(e.getId(), e.getName(), e.getType(), e.getPointId(), pointName,
                Boolean.TRUE.equals(e.getEnabled()), status, e.getLastActiveAt(),
                e.getActuatorState(), e.getActuatorStateAt(),
                e.getCreatedAt() == null ? 0 : e.getCreatedAt(),
                e.getUpdatedAt() == null ? 0 : e.getUpdatedAt());
    }

    public void broadcastStatus(DeviceEntity e) {
        DeviceDto dto = toDto(e, null);
        cacheService.cacheStatus(e.getId(), dto.status());
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("deviceId", dto.id());
        event.put("pointId", dto.pointId());
        event.put("name", dto.name());
        event.put("type", dto.type());
        event.put("enabled", dto.enabled());
        event.put("status", dto.status());
        event.put("actuatorState", dto.actuatorState());
        event.put("lastActiveAt", dto.lastActiveAt());
        eventPublisher.publish("DEVICE_STATUS_CHANGED", event);
    }

    private QueryWrapper<DeviceEntity> buildFilter(String pointId, String type, Boolean enabled, String status) {
        QueryWrapper<DeviceEntity> wrapper = new QueryWrapper<DeviceEntity>().eq("deleted", 0);
        if (pointId != null && !pointId.isBlank()) wrapper.eq("point_id", pointId);
        if (type != null && !type.isBlank()) wrapper.eq("type", type);
        if (enabled != null) wrapper.eq("enabled", enabled);
        if (status != null && !status.isBlank()) {
            if (STATUS_DISABLED.equals(status)) {
                wrapper.eq("enabled", false);
            } else if (STATUS_ONLINE.equals(status) || STATUS_OFFLINE.equals(status)) {
                wrapper.eq("enabled", true).eq("runtime_status", status);
            } else {
                throw ApiException.badRequest("非法设备状态筛选");
            }
        }
        return wrapper;
    }

    private Map<String, String> loadPointNames(List<DeviceEntity> devices) {
        Map<String, String> names = new HashMap<>();
        Set<String> ids = new java.util.HashSet<>();
        for (DeviceEntity d : devices) ids.add(d.getPointId());
        if (ids.isEmpty()) return names;
        for (MonitoringPointEntity p : pointMapper.selectBatchIds(ids)) {
            names.put(p.getId(), p.getName());
        }
        return names;
    }

    private String validateName(String name) {
        if (name == null || name.isBlank()) throw ApiException.badRequest("设备名称不能为空");
        String trimmed = name.trim();
        if (trimmed.length() > 100) throw ApiException.badRequest("设备名称过长");
        return trimmed;
    }

    private void requirePoint(String pointId) {
        if (pointId == null || pointId.isBlank()) throw ApiException.badRequest("必须指定监测点");
        MonitoringPointEntity point = pointMapper.selectById(pointId);
        if (point == null || Integer.valueOf(1).equals(point.getDeleted())) {
            throw ApiException.badRequest("监测点不存在");
        }
    }

    private static String normalizeRuntime(String runtimeStatus) {
        return STATUS_ONLINE.equals(runtimeStatus) ? STATUS_ONLINE : STATUS_OFFLINE;
    }
}
