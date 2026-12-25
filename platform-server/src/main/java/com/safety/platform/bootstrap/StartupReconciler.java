package com.safety.platform.bootstrap;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.safety.platform.command.CommandService;
import com.safety.platform.device.DeviceEntity;
import com.safety.platform.device.mapper.DeviceMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

@Component
@Order(2)
public class StartupReconciler implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(StartupReconciler.class);
    private final DeviceMapper deviceMapper;
    private final CommandService commandService;

    public StartupReconciler(DeviceMapper deviceMapper, CommandService commandService) {
        this.deviceMapper = deviceMapper;
        this.commandService = commandService;
    }

    @Override
    public void run(ApplicationArguments args) {
        long now = System.currentTimeMillis();
        int devices = deviceMapper.update(null, new UpdateWrapper<DeviceEntity>()
                .eq("deleted", 0).set("runtime_status", "OFFLINE").set("updated_at", now));
        int commands = commandService.reconcileStaleCommands();
        log.info("Startup reconciliation: devices marked offline={}, stale commands timed out={}", devices, commands);
    }
}
