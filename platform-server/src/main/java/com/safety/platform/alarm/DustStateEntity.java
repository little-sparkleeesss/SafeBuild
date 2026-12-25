package com.safety.platform.alarm;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("dust_states")
public class DustStateEntity {
    @TableId(type = IdType.INPUT)
    private String pointId;
    private Integer streak;
    private Long lastAlarmCreatedAt;
    private Long updatedAt;

    public String getPointId() { return pointId; }
    public void setPointId(String pointId) { this.pointId = pointId; }
    public Integer getStreak() { return streak; }
    public void setStreak(Integer streak) { this.streak = streak; }
    public Long getLastAlarmCreatedAt() { return lastAlarmCreatedAt; }
    public void setLastAlarmCreatedAt(Long lastAlarmCreatedAt) { this.lastAlarmCreatedAt = lastAlarmCreatedAt; }
    public Long getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Long updatedAt) { this.updatedAt = updatedAt; }
}
