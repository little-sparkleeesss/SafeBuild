package com.safety.platform.command;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.safety.platform.command.mapper.SprayCommandMapper;
import com.safety.platform.config.AppProperties;
import com.safety.platform.device.DeviceEntity;
import com.safety.platform.device.DeviceService;
import com.safety.platform.device.mapper.DeviceMapper;
import com.safety.platform.netty.DeviceSessionRegistry;
import com.safety.platform.ws.MonitorEventPublisher;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Component
public class CommandDispatcher {
    private static final Logger log = LoggerFactory.getLogger(CommandDispatcher.class);
    private final SprayCommandMapper commandMapper;
    private final DeviceMapper deviceMapper;
    private final DeviceSessionRegistry sessionRegistry;
    private final MonitorEventPublisher eventPublisher;
    private final AppProperties properties;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "command-timeout");
        t.setDaemon(true);
        return t;
    });

    public CommandDispatcher(SprayCommandMapper commandMapper, DeviceMapper deviceMapper,
                             DeviceSessionRegistry sessionRegistry, MonitorEventPublisher eventPublisher,
                             AppProperties properties) {
        this.commandMapper = commandMapper;
        this.deviceMapper = deviceMapper;
        this.sessionRegistry = sessionRegistry;
        this.eventPublisher = eventPublisher;
        this.properties = properties;
    }

    @PreDestroy
    public void shutdown() {
        scheduler.shutdownNow();
    }

    public void dispatch(String commandId) {
        SprayCommandEntity command = commandMapper.selectById(commandId);
        if (command == null || !"PENDING".equals(command.getStatus())) return;
        DeviceEntity device = deviceMapper.selectById(command.getDeviceId());
        if (device == null || Integer.valueOf(1).equals(device.getDeleted())) {
            markTerminal(commandId, "FAILED", "DEVICE_DELETED");
            return;
        }
        if (!Boolean.TRUE.equals(device.getEnabled())) {
            markTerminal(commandId, "FAILED", "DEVICE_DISABLED");
            return;
        }
        if (!DeviceService.TYPE_SPRINKLER.equals(device.getType()) || !sessionRegistry.isActive(device.getId())) {
            markTerminal(commandId, "FAILED", "DEVICE_OFFLINE");
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("action", command.getAction());
        if (command.getDurationSec() != null) data.put("durationSec", command.getDurationSec());
        boolean sent = sessionRegistry.send(device.getId(), "COMMAND", command.getId(), data);
        if (!sent) {
            markTerminal(commandId, "FAILED", "WRITE_FAILED");
            return;
        }
        long now = System.currentTimeMillis();
        int updated = commandMapper.update(null, new UpdateWrapper<SprayCommandEntity>()
                .eq("id", commandId).eq("status", "PENDING")
                .set("status", "SENT").set("sent_at", now).set("updated_at", now));
        if (updated > 0) {
            publish(commandId);
            scheduler.schedule(() -> timeoutIfStillSent(commandId), properties.getCommand().getAckTimeoutMs(),
                    TimeUnit.MILLISECONDS);
        }
    }

    public void handleCommandAck(String commandId, boolean accepted, String reason) {
        SprayCommandEntity command = commandMapper.selectById(commandId);
        if (command == null) {
            log.warn("COMMAND_ACK for unknown command {}", commandId);
            return;
        }
        if (!"PENDING".equals(command.getStatus()) && !"SENT".equals(command.getStatus())) {
            log.info("Ignoring late COMMAND_ACK for terminal command {} status={}", commandId, command.getStatus());
            return;
        }
        long now = System.currentTimeMillis();
        UpdateWrapper<SprayCommandEntity> update = new UpdateWrapper<SprayCommandEntity>()
                .eq("id", commandId).in("status", "PENDING", "SENT").set("updated_at", now);
        if (accepted) {
            update.set("status", "ACKED").set("acked_at", now).set("finished_at", now);
            if (command.getSentAt() == null) update.set("sent_at", now);
        } else {
            String failure = "DEVICE_REJECTED";
            if (reason != null && !reason.isBlank()) {
                failure = "DEVICE_REJECTED:" + (reason.length() > 100 ? reason.substring(0, 100) : reason);
            }
            update.set("status", "FAILED").set("failure_reason", failure).set("finished_at", now);
        }
        if (commandMapper.update(null, update) > 0) {
            publish(commandId);
        }
    }

    private void timeoutIfStillSent(String commandId) {
        long now = System.currentTimeMillis();
        int updated = commandMapper.update(null, new UpdateWrapper<SprayCommandEntity>()
                .eq("id", commandId).eq("status", "SENT")
                .set("status", "TIMEOUT").set("failure_reason", "ACK_TIMEOUT")
                .set("finished_at", now).set("updated_at", now));
        if (updated > 0) {
            publish(commandId);
        }
    }

    private void markTerminal(String commandId, String status, String reason) {
        long now = System.currentTimeMillis();
        int updated = commandMapper.update(null, new UpdateWrapper<SprayCommandEntity>()
                .eq("id", commandId).in("status", "PENDING", "SENT")
                .set("status", status).set("failure_reason", reason)
                .set("finished_at", now).set("updated_at", now));
        if (updated > 0) {
            publish(commandId);
        }
    }

    private void publish(String commandId) {
        SprayCommandEntity command = commandMapper.selectById(commandId);
        if (command == null) return;
        DeviceEntity device = deviceMapper.selectById(command.getDeviceId());
        eventPublisher.publish("COMMAND_UPDATED", CommandService.toDto(command, device));
    }
}
