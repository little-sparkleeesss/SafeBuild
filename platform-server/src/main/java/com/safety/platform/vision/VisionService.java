package com.safety.platform.vision;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.safety.platform.alarm.AlarmEntity;
import com.safety.platform.alarm.AlarmService;
import com.safety.platform.alarm.mapper.AlarmMapper;
import com.safety.platform.common.ApiException;
import com.safety.platform.config.AppProperties;
import com.safety.platform.device.DeviceEntity;
import com.safety.platform.device.DeviceService;
import com.safety.platform.device.mapper.DeviceMapper;
import com.safety.platform.point.MonitoringPointEntity;
import com.safety.platform.point.mapper.MonitoringPointMapper;
import com.safety.platform.vision.mapper.VisionEventMapper;
import com.safety.platform.ws.MonitorEventPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

@Service
public class VisionService {
    private static final Logger log = LoggerFactory.getLogger(VisionService.class);
    private static final Pattern EVENT_ID = Pattern.compile("[A-Za-z0-9_.-]{1,64}");
    private static final Pattern SNAPSHOT_URL = Pattern.compile("^/snapshots/[A-Za-z0-9_.-]{1,100}\\.jpg$");

    private final VisionEventMapper visionEventMapper;
    private final DeviceMapper deviceMapper;
    private final MonitoringPointMapper pointMapper;
    private final AlarmMapper alarmMapper;
    private final AlarmService alarmService;
    private final DeviceService deviceService;
    private final MonitorEventPublisher eventPublisher;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final AppProperties properties;

    public VisionService(VisionEventMapper visionEventMapper, DeviceMapper deviceMapper,
                         MonitoringPointMapper pointMapper, AlarmMapper alarmMapper, AlarmService alarmService,
                         DeviceService deviceService, MonitorEventPublisher eventPublisher,
                         TransactionTemplate transactionTemplate, ObjectMapper objectMapper,
                         AppProperties properties) {
        this.visionEventMapper = visionEventMapper;
        this.deviceMapper = deviceMapper;
        this.pointMapper = pointMapper;
        this.alarmMapper = alarmMapper;
        this.alarmService = alarmService;
        this.deviceService = deviceService;
        this.eventPublisher = eventPublisher;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    public Map<String, Object> submit(JsonNode body) {
        ValidatedEvent event = validate(body);
        VisionEventEntity existing = visionEventMapper.selectById(event.eventId);
        if (existing != null) {
            return result("DUPLICATE", existing.getAlarmId());
        }
        DeviceEntity camera = deviceMapper.selectById(event.cameraId);
        if (camera == null || Integer.valueOf(1).equals(camera.getDeleted())
                || !DeviceService.TYPE_CAMERA.equals(camera.getType())
                || !Boolean.TRUE.equals(camera.getEnabled())) {
            throw ApiException.badRequest("摄像头不存在、已停用或类型不匹配");
        }
        long now = System.currentTimeMillis();
        try {
            Map<String, Object> outcome = transactionTemplate.execute(status -> processEvent(event, camera, now));
            if (outcome != null && "CREATED".equals(outcome.get("result"))) {
                AlarmEntity alarm = alarmMapper.selectById((String) outcome.get("alarmId"));
                if (alarm != null) {
                    eventPublisher.publish("ALARM_CREATED", alarmService.summary(alarm));
                }
            }
            return outcome;
        } catch (DuplicateKeyException ex) {
            VisionEventEntity duplicate = visionEventMapper.selectById(event.eventId);
            return result("DUPLICATE", duplicate == null ? null : duplicate.getAlarmId());
        }
    }

    private Map<String, Object> processEvent(ValidatedEvent event, DeviceEntity camera, long now) {
        List<AlarmEntity> active = alarmMapper.selectList(new QueryWrapper<AlarmEntity>()
                .eq("type", AlarmService.TYPE_AI).eq("device_id", camera.getId())
                .in("status", "OPEN", "ACKNOWLEDGED").orderByAsc("created_at"));
        VisionEventEntity record = new VisionEventEntity();
        record.setEventId(event.eventId);
        record.setCameraId(event.cameraId);
        record.setType("NO_HELMET");
        record.setConfidence(event.confidence);
        record.setBbox(event.bboxJson);
        record.setSnapshotUrl(event.snapshotUrl);
        record.setEventTs(event.ts);
        record.setReceivedAt(now);
        if (!active.isEmpty()) {
            record.setResult("SUPPRESSED");
            record.setAlarmId(active.get(0).getId());
            visionEventMapper.insert(record);
            return result("SUPPRESSED", active.get(0).getId());
        }
        String alarmId = UUID.randomUUID().toString();
        ObjectNode evidence = objectMapper.createObjectNode();
        evidence.put("cameraId", camera.getId());
        evidence.put("type", "NO_HELMET");
        evidence.put("eventId", event.eventId);
        evidence.put("confidence", event.confidence);
        ArrayNode bbox = evidence.putArray("bbox");
        for (double v : event.bbox) bbox.add(v);
        evidence.put("snapshotUrl", event.snapshotUrl);
        evidence.put("eventTs", event.ts);

        AlarmEntity alarm = new AlarmEntity();
        alarm.setId(alarmId);
        alarm.setType(AlarmService.TYPE_AI);
        alarm.setSource("AI_VISION");
        alarm.setLevel("CRITICAL");
        alarm.setStatus("OPEN");
        alarm.setPointId(camera.getPointId());
        alarm.setDeviceId(camera.getId());
        alarm.setTriggeredAt(event.ts);
        alarm.setCreatedAt(now);
        alarm.setUpdatedAt(now);
        alarm.setEvidence(writeJson(evidence));
        alarmMapper.insert(alarm);
        record.setResult("CREATED");
        record.setAlarmId(alarmId);
        visionEventMapper.insert(record);
        log.info("AI alarm created alarmId={} cameraId={} eventId={}", alarmId, camera.getId(), event.eventId);
        return result("CREATED", alarmId);
    }

    private ValidatedEvent validate(JsonNode body) {
        if (body == null || !body.isObject()) throw ApiException.badRequest("请求体必须是 JSON 对象");
        String eventId = text(body, "eventId");
        if (eventId == null || !EVENT_ID.matcher(eventId).matches()) throw ApiException.badRequest("eventId 非法");
        String cameraId = text(body, "cameraId");
        if (cameraId == null || cameraId.isBlank() || cameraId.length() > 64) throw ApiException.badRequest("cameraId 非法");
        String type = text(body, "type");
        if (!"NO_HELMET".equals(type)) throw ApiException.badRequest("type 首版仅支持 NO_HELMET");
        JsonNode tsNode = body.get("ts");
        if (tsNode == null || !tsNode.isIntegralNumber() || !tsNode.canConvertToLong()) {
            throw ApiException.badRequest("ts 必须是毫秒整数时间戳");
        }
        long ts = tsNode.asLong();
        if (Math.abs(System.currentTimeMillis() - ts) > properties.getAlarm().getAiTsSkewMs()) {
            throw ApiException.badRequest("ts 与服务器时间偏差超过允许范围");
        }
        JsonNode confNode = body.get("confidence");
        if (confNode == null || !confNode.isNumber()) throw ApiException.badRequest("confidence 必须是数值");
        double confidence = confNode.asDouble();
        if (!Double.isFinite(confidence) || confidence < 0 || confidence > 1) {
            throw ApiException.badRequest("confidence 超出范围");
        }
        if (confidence < properties.getAlarm().getAiMinConfidence()) {
            throw ApiException.badRequest("confidence 低于识别阈值");
        }
        JsonNode bboxNode = body.get("bbox");
        if (bboxNode == null || !bboxNode.isArray() || bboxNode.size() != 4) {
            throw ApiException.badRequest("bbox 必须是 4 个数值");
        }
        double[] bbox = new double[4];
        for (int i = 0; i < 4; i++) {
            JsonNode n = bboxNode.get(i);
            if (!n.isNumber() || !Double.isFinite(n.asDouble()) || n.asDouble() < 0) {
                throw ApiException.badRequest("bbox 坐标非法");
            }
            bbox[i] = n.asDouble();
        }
        if (bbox[0] >= bbox[2] || bbox[1] >= bbox[3]) throw ApiException.badRequest("bbox 需满足 x1<x2 且 y1<y2");
        String snapshotUrl = text(body, "snapshotUrl");
        if (snapshotUrl == null || !SNAPSHOT_URL.matcher(snapshotUrl).matches()) {
            throw ApiException.badRequest("snapshotUrl 格式非法");
        }
        String filename = snapshotUrl.substring("/snapshots/".length());
        Path file = Paths.get(properties.getSnapshot().getDir()).resolve(filename).normalize();
        if (!file.startsWith(Paths.get(properties.getSnapshot().getDir()).normalize()) || !Files.isRegularFile(file)) {
            throw ApiException.badRequest("抓拍文件不存在");
        }
        return new ValidatedEvent(eventId, cameraId, ts, confidence, bbox, snapshotUrl, bboxNode.toString());
    }

    private String text(JsonNode body, String field) {
        JsonNode node = body.get(field);
        return node != null && node.isTextual() ? node.asText() : null;
    }

    private String writeJson(ObjectNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize evidence", ex);
        }
    }

    private static Map<String, Object> result(String result, String alarmId) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("result", result);
        map.put("alarmId", alarmId);
        return map;
    }

    public List<Map<String, Object>> listInternalCameras() {
        List<DeviceEntity> cameras = deviceMapper.selectList(new QueryWrapper<DeviceEntity>()
                .eq("deleted", 0).eq("type", DeviceService.TYPE_CAMERA).eq("enabled", true)
                .orderByAsc("created_at"));
        Map<String, String> pointNames = new LinkedHashMap<>();
        for (MonitoringPointEntity p : pointMapper.selectList(null)) pointNames.put(p.getId(), p.getName());
        List<Map<String, Object>> items = new ArrayList<>();
        for (DeviceEntity camera : cameras) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", camera.getId());
            item.put("name", camera.getName());
            item.put("pointId", camera.getPointId());
            item.put("pointName", pointNames.get(camera.getPointId()));
            item.put("pullUrl", properties.getCamera().getInternalRtmpBaseUrl() + "/" + camera.getId());
            items.add(item);
        }
        return items;
    }

    private record ValidatedEvent(String eventId, String cameraId, long ts, double confidence,
                                  double[] bbox, String snapshotUrl, String bboxJson) {}
}
