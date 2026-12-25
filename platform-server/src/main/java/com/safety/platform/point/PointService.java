package com.safety.platform.point;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.safety.platform.common.ApiException;
import com.safety.platform.common.PageResult;
import com.safety.platform.common.Paging;
import com.safety.platform.device.DeviceEntity;
import com.safety.platform.device.mapper.DeviceMapper;
import com.safety.platform.point.mapper.MonitoringPointMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class PointService {
    private final MonitoringPointMapper pointMapper;
    private final DeviceMapper deviceMapper;

    public PointService(MonitoringPointMapper pointMapper, DeviceMapper deviceMapper) {
        this.pointMapper = pointMapper;
        this.deviceMapper = deviceMapper;
    }

    public PageResult<PointDto> list(Integer pageParam, Integer sizeParam) {
        int page = Paging.page(pageParam);
        int size = Paging.size(sizeParam);
        QueryWrapper<MonitoringPointEntity> countWrapper = new QueryWrapper<MonitoringPointEntity>().eq("deleted", 0);
        long total = pointMapper.selectCount(countWrapper);
        List<MonitoringPointEntity> rows = pointMapper.selectList(new QueryWrapper<MonitoringPointEntity>()
                .eq("deleted", 0).orderByAsc("created_at")
                .last("LIMIT " + size + " OFFSET " + Paging.offset(page, size)));
        List<PointDto> items = rows.stream().map(this::toDto).toList();
        return PageResult.of(items, total, page, size);
    }

    public List<PointDto> listAll() {
        return pointMapper.selectList(new QueryWrapper<MonitoringPointEntity>()
                        .eq("deleted", 0).orderByAsc("created_at"))
                .stream().map(this::toDto).toList();
    }

    public PointDto get(String id) {
        return toDto(requirePoint(id));
    }

    public MonitoringPointEntity requirePoint(String id) {
        MonitoringPointEntity point = pointMapper.selectById(id);
        if (point == null || Integer.valueOf(1).equals(point.getDeleted())) {
            throw ApiException.notFound("监测点不存在");
        }
        return point;
    }

    @Transactional
    public PointDto create(String name, String description, double x, double y, double z) {
        String cleanName = requireName(name);
        ensureNameUnique(cleanName, null);
        long now = System.currentTimeMillis();
        MonitoringPointEntity entity = new MonitoringPointEntity();
        entity.setId(UUID.randomUUID().toString());
        entity.setName(cleanName);
        entity.setDescription(description);
        entity.setX(x);
        entity.setY(y);
        entity.setZ(z);
        entity.setDeleted(0);
        entity.setCreatedAt(now);
        entity.setUpdatedAt(now);
        pointMapper.insert(entity);
        return toDto(entity);
    }

    @Transactional
    public PointDto update(String id, String name, String description, Double x, Double y, Double z) {
        MonitoringPointEntity entity = requirePoint(id);
        if (name != null) {
            String cleanName = requireName(name);
            ensureNameUnique(cleanName, id);
            entity.setName(cleanName);
        }
        if (description != null) entity.setDescription(description);
        if (x != null) entity.setX(x);
        if (y != null) entity.setY(y);
        if (z != null) entity.setZ(z);
        entity.setUpdatedAt(System.currentTimeMillis());
        pointMapper.updateById(entity);
        return toDto(entity);
    }

    @Transactional
    public void delete(String id) {
        MonitoringPointEntity entity = requirePoint(id);
        long deviceCount = deviceMapper.selectCount(new QueryWrapper<DeviceEntity>()
                .eq("point_id", id).eq("deleted", 0));
        if (deviceCount > 0) {
            throw ApiException.conflict("该监测点仍绑定 " + deviceCount + " 台未删除设备，无法删除");
        }
        entity.setDeleted(1);
        entity.setUpdatedAt(System.currentTimeMillis());
        pointMapper.updateById(entity);
    }

    public long countDevices(String pointId) {
        return deviceMapper.selectCount(new QueryWrapper<DeviceEntity>()
                .eq("point_id", pointId).eq("deleted", 0));
    }

    private String requireName(String name) {
        if (name == null || name.isBlank()) throw ApiException.badRequest("监测点名称不能为空");
        String trimmed = name.trim();
        if (trimmed.length() > 100) throw ApiException.badRequest("监测点名称过长");
        return trimmed;
    }

    private void ensureNameUnique(String name, String excludeId) {
        QueryWrapper<MonitoringPointEntity> wrapper = new QueryWrapper<MonitoringPointEntity>().eq("name", name);
        if (excludeId != null) wrapper.ne("id", excludeId);
        if (pointMapper.selectCount(wrapper) > 0) {
            throw ApiException.conflict("监测点名称已存在");
        }
    }

    private PointDto toDto(MonitoringPointEntity e) {
        return new PointDto(e.getId(), e.getName(), e.getDescription(), e.getX(), e.getY(), e.getZ(),
                countDevices(e.getId()), e.getCreatedAt(), e.getUpdatedAt());
    }
}
