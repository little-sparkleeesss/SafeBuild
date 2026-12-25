package com.safety.platform.camera;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.safety.platform.device.DeviceEntity;
import com.safety.platform.device.DeviceService;
import com.safety.platform.device.mapper.DeviceMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.Set;

@Component
public class CameraReconciler {
    private static final Logger log = LoggerFactory.getLogger(CameraReconciler.class);
    private final CameraControlClient controlClient;
    private final DeviceMapper deviceMapper;
    private final DeviceService deviceService;

    public CameraReconciler(CameraControlClient controlClient, DeviceMapper deviceMapper, DeviceService deviceService) {
        this.controlClient = controlClient;
        this.deviceMapper = deviceMapper;
        this.deviceService = deviceService;
    }

    @Scheduled(fixedDelayString = "${app.camera.reconcile-interval-ms:5000}", initialDelay = 3000)
    public void reconcile() {
        Optional<Set<String>> activeOpt = controlClient.fetchActivePublishers();
        if (activeOpt.isEmpty()) return;
        Set<String> active = activeOpt.get();
        List<DeviceEntity> cameras = deviceMapper.selectList(new QueryWrapper<DeviceEntity>()
                .eq("deleted", 0).eq("type", DeviceService.TYPE_CAMERA));
        for (DeviceEntity camera : cameras) {
            if (!Boolean.TRUE.equals(camera.getEnabled())) continue;
            String desired = active.contains(camera.getId()) ? DeviceService.STATUS_ONLINE : DeviceService.STATUS_OFFLINE;
            String current = DeviceService.STATUS_ONLINE.equals(camera.getRuntimeStatus())
                    ? DeviceService.STATUS_ONLINE : DeviceService.STATUS_OFFLINE;
            if (!desired.equals(current)) {
                log.info("Camera {} status reconciled {} -> {}", camera.getId(), current, desired);
                deviceService.updateRuntimeStatus(camera.getId(), desired);
            }
        }
    }
}
