package com.safety.platform.dashboard;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.safety.platform.alarm.AlarmDto;
import com.safety.platform.alarm.AlarmEntity;
import com.safety.platform.alarm.AlarmService;
import com.safety.platform.alarm.mapper.AlarmMapper;
import com.safety.platform.common.ApiResponse;
import com.safety.platform.device.DeviceDto;
import com.safety.platform.device.DeviceEntity;
import com.safety.platform.device.DeviceService;
import com.safety.platform.device.mapper.DeviceMapper;
import com.safety.platform.point.MonitoringPointEntity;
import com.safety.platform.point.mapper.MonitoringPointMapper;
import com.safety.platform.telemetry.TelemetryQueryService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/dashboard")
public class DashboardController {
    private final MonitoringPointMapper pointMapper;
    private final DeviceMapper deviceMapper;
    private final DeviceService deviceService;
    private final AlarmMapper alarmMapper;
    private final AlarmService alarmService;
    private final TelemetryQueryService telemetryQueryService;

    public DashboardController(MonitoringPointMapper pointMapper, DeviceMapper deviceMapper,
                               DeviceService deviceService, AlarmMapper alarmMapper, AlarmService alarmService,
                               TelemetryQueryService telemetryQueryService) {
        this.pointMapper = pointMapper;
        this.deviceMapper = deviceMapper;
        this.deviceService = deviceService;
        this.alarmMapper = alarmMapper;
        this.alarmService = alarmService;
        this.telemetryQueryService = telemetryQueryService;
    }

    @GetMapping("/overview")
    public ApiResponse<Map<String, Object>> overview() {
        List<MonitoringPointEntity> points = pointMapper.selectList(new QueryWrapper<MonitoringPointEntity>()
                .eq("deleted", 0).orderByAsc("created_at"));
        List<DeviceEntity> devices = deviceMapper.selectList(new QueryWrapper<DeviceEntity>()
                .eq("deleted", 0).orderByAsc("created_at"));
        Map<String, List<DeviceEntity>> devicesByPoint = new LinkedHashMap<>();
        for (DeviceEntity d : devices) {
            devicesByPoint.computeIfAbsent(d.getPointId(), k -> new ArrayList<>()).add(d);
        }
        List<Map<String, Object>> pointItems = new ArrayList<>();
        for (MonitoringPointEntity p : points) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", p.getId());
            item.put("name", p.getName());
            item.put("x", p.getX());
            item.put("y", p.getY());
            item.put("z", p.getZ());
            item.put("latest", telemetryQueryService.latestForPoint(p.getId()));
            item.put("activeAlarmCount", alarmMapper.selectCount(new QueryWrapper<AlarmEntity>()
                    .eq("point_id", p.getId()).in("status", "OPEN", "ACKNOWLEDGED")));
            item.put("deviceSummary", summarize(devicesByPoint.getOrDefault(p.getId(), List.of())));
            pointItems.add(item);
        }
        List<Map<String, Object>> sprinklers = new ArrayList<>();
        for (DeviceEntity d : devices) {
            if (!DeviceService.TYPE_SPRINKLER.equals(d.getType())) continue;
            DeviceDto dto = deviceService.get(d.getId());
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("deviceId", dto.id());
            s.put("name", dto.name());
            s.put("pointId", dto.pointId());
            s.put("pointName", dto.pointName());
            s.put("status", dto.status());
            s.put("online", "ONLINE".equals(dto.status()));
            s.put("actuatorState", dto.actuatorState());
            s.put("actuatorStateAt", dto.actuatorStateAt());
            sprinklers.add(s);
        }
        List<AlarmDto> recentAlarms = alarmService.list(null, null, null, null, null, null, null, 1, 5).getItems();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("points", pointItems);
        data.put("deviceSummary", summarize(devices));
        data.put("activeAlarmCount", alarmMapper.selectCount(new QueryWrapper<AlarmEntity>()
                .in("status", "OPEN", "ACKNOWLEDGED")));
        data.put("recentAlarms", recentAlarms);
        data.put("sprinklers", sprinklers);
        return ApiResponse.ok(data);
    }

    private Map<String, Object> summarize(List<DeviceEntity> devices) {
        int total = devices.size();
        int online = 0;
        int offline = 0;
        int disabled = 0;
        for (DeviceEntity d : devices) {
            if (!Boolean.TRUE.equals(d.getEnabled())) {
                disabled++;
            } else if (DeviceService.STATUS_ONLINE.equals(d.getRuntimeStatus())) {
                online++;
            } else {
                offline++;
            }
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", total);
        summary.put("online", online);
        summary.put("offline", offline);
        summary.put("disabled", disabled);
        return summary;
    }
}
