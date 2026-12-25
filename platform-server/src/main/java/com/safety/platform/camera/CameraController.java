package com.safety.platform.camera;

import com.safety.platform.common.ApiException;
import com.safety.platform.device.DeviceEntity;
import com.safety.platform.device.DeviceService;
import com.safety.platform.device.mapper.DeviceMapper;
import com.safety.platform.point.MonitoringPointEntity;
import com.safety.platform.point.mapper.MonitoringPointMapper;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/cameras")
public class CameraController {
    private final DeviceMapper deviceMapper;
    private final MonitoringPointMapper pointMapper;

    public CameraController(DeviceMapper deviceMapper, MonitoringPointMapper pointMapper) {
        this.deviceMapper = deviceMapper;
        this.pointMapper = pointMapper;
    }

    @GetMapping("/{deviceId}/stream")
    public com.safety.platform.common.ApiResponse<Map<String, Object>> stream(@PathVariable String deviceId) {
        DeviceEntity device = deviceMapper.selectById(deviceId);
        if (device == null || Integer.valueOf(1).equals(device.getDeleted())
                || !DeviceService.TYPE_CAMERA.equals(device.getType())) {
            throw ApiException.notFound("摄像头不存在");
        }
        MonitoringPointEntity point = pointMapper.selectById(device.getPointId());
        boolean enabled = Boolean.TRUE.equals(device.getEnabled());
        boolean online = enabled && DeviceService.STATUS_ONLINE.equals(device.getRuntimeStatus());
        String status = !enabled ? DeviceService.STATUS_DISABLED
                : (online ? DeviceService.STATUS_ONLINE : DeviceService.STATUS_OFFLINE);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("deviceId", device.getId());
        data.put("name", device.getName());
        data.put("pointId", device.getPointId());
        data.put("pointName", point == null ? null : point.getName());
        data.put("online", online);
        data.put("enabled", enabled);
        data.put("status", status);
        data.put("hlsUrl", "/hls/" + device.getId() + ".m3u8");
        data.put("lastActiveAt", device.getLastActiveAt());
        return com.safety.platform.common.ApiResponse.ok(data);
    }
}
