package com.safety.platform.telemetry;

import com.safety.platform.common.ApiException;
import com.safety.platform.device.DeviceEntity;
import com.safety.platform.device.mapper.DeviceMapper;
import com.safety.platform.point.MonitoringPointEntity;
import com.safety.platform.point.mapper.MonitoringPointMapper;
import com.safety.platform.telemetry.mapper.TelemetryMapper;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class TelemetryQueryService {
    private static final long MAX_RANGE_MS = 7L * 24 * 3600 * 1000;
    private static final Map<String, String> METRIC_COLUMNS = Map.of(
            "pm10", "pm10", "noise", "noise", "temperature", "temperature",
            "humidity", "humidity", "windSpeed", "wind_speed");

    private final TelemetryMapper telemetryMapper;
    private final TelemetryCacheService cacheService;
    private final MonitoringPointMapper pointMapper;
    private final DeviceMapper deviceMapper;

    public TelemetryQueryService(TelemetryMapper telemetryMapper, TelemetryCacheService cacheService,
                                 MonitoringPointMapper pointMapper, DeviceMapper deviceMapper) {
        this.telemetryMapper = telemetryMapper;
        this.cacheService = cacheService;
        this.pointMapper = pointMapper;
        this.deviceMapper = deviceMapper;
    }

    public Map<String, Object> latest(String pointId) {
        List<LatestTelemetryDto> items = new ArrayList<>();
        if (pointId != null && !pointId.isBlank()) {
            LatestTelemetryDto dto = latestForPoint(pointId);
            if (dto != null) items.add(dto);
        } else {
            List<MonitoringPointEntity> points = pointMapper.selectList(
                    new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<MonitoringPointEntity>()
                            .eq("deleted", 0).orderByAsc("created_at"));
            for (MonitoringPointEntity point : points) {
                LatestTelemetryDto dto = latestForPoint(point.getId());
                if (dto != null) items.add(dto);
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("items", items);
        return data;
    }

    public LatestTelemetryDto latestForPoint(String pointId) {
        LatestTelemetryDto cached = cacheService.getPointLatest(pointId);
        if (cached != null) return cached;
        TelemetryEntity entity = telemetryMapper.selectLatestByPoint(pointId);
        if (entity == null) return null;
        LatestTelemetryDto dto = LatestTelemetryDto.from(entity);
        cacheService.cacheLatest(dto);
        return dto;
    }

    public Map<String, Object> history(String deviceId, String metricParam, Long fromParam, Long toParam,
                                       String intervalParam) {
        DeviceEntity device = deviceMapper.selectById(deviceId);
        if (device == null) throw ApiException.notFound("设备不存在");
        String metric = metricParam == null || metricParam.isBlank() ? "pm10" : metricParam;
        String column = METRIC_COLUMNS.get(metric);
        if (column == null) throw ApiException.badRequest("不支持的指标: " + metric);
        String interval = intervalParam == null || intervalParam.isBlank() ? "raw" : intervalParam;
        if (!interval.equals("raw") && !interval.equals("1m") && !interval.equals("5m")) {
            throw ApiException.badRequest("interval 仅支持 raw、1m、5m");
        }
        long now = System.currentTimeMillis();
        long to = toParam == null ? now : toParam;
        long from = fromParam == null ? to - 3600_000L : fromParam;
        if (from > to) throw ApiException.badRequest("from 不能大于 to");
        if (to - from > MAX_RANGE_MS) throw ApiException.badRequest("查询时间跨度不能超过 7 天");

        List<MetricPointRow> points;
        if (interval.equals("raw")) {
            points = telemetryMapper.selectRawDesc(deviceId, column, from, to, 5000);
            Collections.reverse(points);
        } else {
            long bucketMs = interval.equals("1m") ? 60_000L : 300_000L;
            points = telemetryMapper.selectAggregated(deviceId, column, bucketMs, from, to);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("deviceId", deviceId);
        data.put("metric", metric);
        data.put("interval", interval);
        data.put("from", from);
        data.put("to", to);
        data.put("points", points);
        return data;
    }
}
