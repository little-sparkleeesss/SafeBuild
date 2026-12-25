package com.safety.platform.telemetry.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.safety.platform.telemetry.MetricPointRow;
import com.safety.platform.telemetry.TelemetryEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface TelemetryMapper extends BaseMapper<TelemetryEntity> {

    @Select("SELECT t.* FROM telemetry t WHERE t.point_id = #{pointId} ORDER BY t.received_at DESC, t.id DESC LIMIT 1")
    TelemetryEntity selectLatestByPoint(@Param("pointId") String pointId);

    @Select("SELECT FLOOR(ts / #{bucketMs}) * #{bucketMs} AS ts, AVG(${column}) AS value " +
            "FROM telemetry WHERE device_id = #{deviceId} AND ts >= #{from} AND ts <= #{to} " +
            "GROUP BY FLOOR(ts / #{bucketMs}) * #{bucketMs} ORDER BY ts ASC")
    List<MetricPointRow> selectAggregated(@Param("deviceId") String deviceId,
                                          @Param("column") String column,
                                          @Param("bucketMs") long bucketMs,
                                          @Param("from") long from,
                                          @Param("to") long to);

    @Select("SELECT ts AS ts, ${column} AS value FROM telemetry " +
            "WHERE device_id = #{deviceId} AND ts >= #{from} AND ts <= #{to} " +
            "ORDER BY ts DESC, id DESC LIMIT #{limit}")
    List<MetricPointRow> selectRawDesc(@Param("deviceId") String deviceId,
                                       @Param("column") String column,
                                       @Param("from") long from,
                                       @Param("to") long to,
                                       @Param("limit") int limit);
}
