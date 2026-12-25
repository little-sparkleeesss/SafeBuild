package com.safety.platform.telemetry;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

@Service
public class TelemetryCacheService {
    private static final Logger log = LoggerFactory.getLogger(TelemetryCacheService.class);
    private static final Duration LATEST_TTL = Duration.ofHours(24);
    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    public TelemetryCacheService(StringRedisTemplate redis, ObjectMapper objectMapper) {
        this.redis = redis;
        this.objectMapper = objectMapper;
    }

    public void cacheLatest(LatestTelemetryDto dto) {
        try {
            String json = objectMapper.writeValueAsString(dto);
            redis.opsForValue().set("telemetry:latest:device:" + dto.deviceId(), json, LATEST_TTL);
            redis.opsForValue().set("telemetry:latest:point:" + dto.pointId(), json, LATEST_TTL);
        } catch (Exception ex) {
            log.debug("Redis latest cache write failed: {}", ex.getMessage());
        }
    }

    public LatestTelemetryDto getPointLatest(String pointId) {
        try {
            String json = redis.opsForValue().get("telemetry:latest:point:" + pointId);
            if (json != null) {
                return objectMapper.readValue(json, LatestTelemetryDto.class);
            }
        } catch (Exception ex) {
            log.debug("Redis latest cache read failed: {}", ex.getMessage());
        }
        return null;
    }

    public void cacheStatus(String deviceId, String status) {
        try {
            redis.opsForValue().set("device:status:" + deviceId, status, LATEST_TTL);
        } catch (Exception ex) {
            log.debug("Redis status cache write failed: {}", ex.getMessage());
        }
    }

    public void cacheActuator(String deviceId, String state) {
        try {
            if (state == null) {
                redis.delete("device:actuator:" + deviceId);
            } else {
                redis.opsForValue().set("device:actuator:" + deviceId, state, LATEST_TTL);
            }
        } catch (Exception ex) {
            log.debug("Redis actuator cache write failed: {}", ex.getMessage());
        }
    }
}
