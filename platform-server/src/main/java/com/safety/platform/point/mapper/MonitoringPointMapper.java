package com.safety.platform.point.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.safety.platform.point.MonitoringPointEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface MonitoringPointMapper extends BaseMapper<MonitoringPointEntity> {
    @Select("SELECT id FROM monitoring_points WHERE id = #{id} FOR UPDATE")
    String lockById(@Param("id") String id);
}
