package com.safety.platform.vision;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

@TableName("vision_events")
public class VisionEventEntity {
    @TableId(type = IdType.INPUT)
    private String eventId;
    private String cameraId;
    private String type;
    private Double confidence;
    private String bbox;
    private String snapshotUrl;
    private Long eventTs;
    private Long receivedAt;
    private String result;
    private String alarmId;

    public String getEventId() { return eventId; }
    public void setEventId(String eventId) { this.eventId = eventId; }
    public String getCameraId() { return cameraId; }
    public void setCameraId(String cameraId) { this.cameraId = cameraId; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public Double getConfidence() { return confidence; }
    public void setConfidence(Double confidence) { this.confidence = confidence; }
    public String getBbox() { return bbox; }
    public void setBbox(String bbox) { this.bbox = bbox; }
    public String getSnapshotUrl() { return snapshotUrl; }
    public void setSnapshotUrl(String snapshotUrl) { this.snapshotUrl = snapshotUrl; }
    public Long getEventTs() { return eventTs; }
    public void setEventTs(Long eventTs) { this.eventTs = eventTs; }
    public Long getReceivedAt() { return receivedAt; }
    public void setReceivedAt(Long receivedAt) { this.receivedAt = receivedAt; }
    public String getResult() { return result; }
    public void setResult(String result) { this.result = result; }
    public String getAlarmId() { return alarmId; }
    public void setAlarmId(String alarmId) { this.alarmId = alarmId; }
}
