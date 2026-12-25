package com.safety.platform.ws;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class MonitorEventPublisher {
    private static final Logger log = LoggerFactory.getLogger(MonitorEventPublisher.class);
    private final MonitorWebSocketHandler handler;
    private final ObjectMapper objectMapper;

    public MonitorEventPublisher(MonitorWebSocketHandler handler, ObjectMapper objectMapper) {
        this.handler = handler;
        this.objectMapper = objectMapper;
    }

    public void publish(String type, Object data) {
        try {
            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put("type", type);
            envelope.put("ts", System.currentTimeMillis());
            envelope.put("data", data);
            handler.broadcast(objectMapper.writeValueAsString(envelope));
        } catch (Exception ex) {
            log.warn("Failed to publish ws event {}: {}", type, ex.getMessage());
        }
    }
}
