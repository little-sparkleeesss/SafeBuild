package com.safety.platform.command;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.safety.platform.command.mapper.SprayCommandMapper;
import com.safety.platform.common.ApiException;
import com.safety.platform.common.PageResult;
import com.safety.platform.common.Paging;
import com.safety.platform.config.AppProperties;
import com.safety.platform.device.DeviceEntity;
import com.safety.platform.device.DeviceService;
import com.safety.platform.device.mapper.DeviceMapper;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

@Service
public class CommandService {
    public static final String ACTION_ON = "SPRAY_ON";
    public static final String ACTION_OFF = "SPRAY_OFF";
    private final SprayCommandMapper commandMapper;
    private final DeviceMapper deviceMapper;
    private final CommandDispatcher dispatcher;
    private final AppProperties properties;

    public CommandService(SprayCommandMapper commandMapper, DeviceMapper deviceMapper,
                          CommandDispatcher dispatcher, AppProperties properties) {
        this.commandMapper = commandMapper;
        this.deviceMapper = deviceMapper;
        this.dispatcher = dispatcher;
        this.properties = properties;
    }

    public CommandDto createManual(String deviceId, String action, Integer durationSec) {
        if (!ACTION_ON.equals(action) && !ACTION_OFF.equals(action)) {
            throw ApiException.badRequest("action 仅支持 SPRAY_ON 或 SPRAY_OFF");
        }
        DeviceEntity device = deviceMapper.selectById(deviceId);
        if (device == null || Integer.valueOf(1).equals(device.getDeleted())) {
            throw ApiException.notFound("设备不存在");
        }
        if (!DeviceService.TYPE_SPRINKLER.equals(device.getType())) {
            throw ApiException.badRequest("目标设备不是喷淋器");
        }
        if (!Boolean.TRUE.equals(device.getEnabled())) {
            throw ApiException.conflict("设备已停用，无法下发命令");
        }
        Integer duration = null;
        if (ACTION_ON.equals(action)) {
            duration = durationSec == null ? properties.getCommand().getDefaultSpraySeconds() : durationSec;
            if (duration < 1 || duration > properties.getCommand().getMaxSpraySeconds()) {
                throw ApiException.badRequest("durationSec 必须在 1～" + properties.getCommand().getMaxSpraySeconds() + " 秒之间");
            }
        }
        long now = System.currentTimeMillis();
        SprayCommandEntity command = new SprayCommandEntity();
        command.setId(UUID.randomUUID().toString());
        command.setDeviceId(deviceId);
        command.setAction(action);
        command.setDurationSec(duration);
        command.setSource("MANUAL");
        command.setAlarmId(null);
        command.setStatus("PENDING");
        command.setCreatedAt(now);
        command.setUpdatedAt(now);
        commandMapper.insert(command);
        dispatcher.dispatch(command.getId());
        return get(command.getId());
    }

    public CommandDto get(String id) {
        SprayCommandEntity command = commandMapper.selectById(id);
        if (command == null) throw ApiException.notFound("命令不存在");
        return toDto(command, deviceMapper.selectById(command.getDeviceId()));
    }

    public PageResult<CommandDto> listByDevice(String deviceId, Integer pageParam, Integer sizeParam) {
        int page = Paging.page(pageParam);
        int size = Paging.size(sizeParam);
        DeviceEntity device = deviceMapper.selectById(deviceId);
        if (device == null || Integer.valueOf(1).equals(device.getDeleted())) {
            throw ApiException.notFound("设备不存在");
        }
        long total = commandMapper.selectCount(new QueryWrapper<SprayCommandEntity>().eq("device_id", deviceId));
        List<SprayCommandEntity> rows = commandMapper.selectList(new QueryWrapper<SprayCommandEntity>()
                .eq("device_id", deviceId).orderByDesc("created_at").orderByDesc("id")
                .last("LIMIT " + size + " OFFSET " + Paging.offset(page, size)));
        List<CommandDto> items = rows.stream().map(c -> toDto(c, device)).toList();
        return PageResult.of(items, total, page, size);
    }

    public List<CommandDto> listByIds(List<String> ids) {
        if (ids == null || ids.isEmpty()) return List.of();
        return ids.stream().map(commandMapper::selectById).filter(java.util.Objects::nonNull)
                .map(c -> toDto(c, deviceMapper.selectById(c.getDeviceId()))).toList();
    }

    public int reconcileStaleCommands() {
        long now = System.currentTimeMillis();
        return commandMapper.update(null, new UpdateWrapper<SprayCommandEntity>()
                .in("status", "PENDING", "SENT")
                .set("status", "TIMEOUT").set("failure_reason", "ACK_TIMEOUT")
                .set("finished_at", now).set("updated_at", now));
    }

    public static CommandDto toDto(SprayCommandEntity c, DeviceEntity d) {
        return new CommandDto(c.getId(), c.getDeviceId(), d == null ? null : d.getName(),
                d == null ? null : d.getPointId(), c.getAction(), c.getDurationSec(), c.getSource(),
                c.getAlarmId(), c.getStatus(), c.getFailureReason(), c.getCreatedAt(), c.getSentAt(),
                c.getAckedAt(), c.getFinishedAt(), c.getUpdatedAt());
    }
}
