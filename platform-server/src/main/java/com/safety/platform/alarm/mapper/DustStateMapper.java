package com.safety.platform.alarm.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.safety.platform.alarm.DustStateEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface DustStateMapper extends BaseMapper<DustStateEntity> {
    @Select("SELECT * FROM dust_states WHERE point_id = #{pointId} FOR UPDATE")
    DustStateEntity selectForUpdate(@Param("pointId") String pointId);
}
