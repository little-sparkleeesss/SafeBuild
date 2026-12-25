package com.safety.platform.ws;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.safety.platform.auth.JwtService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

@Component
public class MonitorWebSocketHandler extends TextWebSocketHandler {
    private static final Logger log = LoggerFactory.getLogger(MonitorWebSocketHandler.class);
    private static final String AUTHED_ATTR = "authenticated";

    private final JwtService jwtService;
    private final ObjectMapper objectMapper;
    private final Set<WebSocketSession> sessions = ConcurrentHashMap.newKeySet();
    private final Map<String, ScheduledExecutorService> authTimers = new ConcurrentHashMap<>();

    public MonitorWebSocketHandler(JwtService jwtService, ObjectMapper objectMapper) {
        this.jwtService = jwtService;
        this.objectMapper = objectMapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "ws-auth-timeout");
            t.setDaemon(true);
            return t;
        });
        authTimers.put(session.getId(), timer);
        timer.schedule(() -> {
            if (!Boolean.TRUE.equals(session.getAttributes().get(AUTHED_ATTR))) {
                closeQuietly(session, new CloseStatus(4001, "auth timeout"));
            }
        }, 5, TimeUnit.SECONDS);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        if (Boolean.TRUE.equals(session.getAttributes().get(AUTHED_ATTR))) {
            return;
        }
        try {
            var node = objectMapper.readTree(message.getPayload());
            if (!"AUTH".equals(node.path("type").asText())) {
                closeQuietly(session, new CloseStatus(4001, "auth required"));
                return;
            }
            String token = node.path("token").asText("");
            jwtService.parse(token);
            session.getAttributes().put(AUTHED_ATTR, true);
            sessions.add(session);
            cancelTimer(session.getId());
            send(session, objectMapper.writeValueAsString(Map.of(
                    "type", "AUTH_OK", "ts", System.currentTimeMillis(), "data", Map.of())));
        } catch (Exception ex) {
            closeQuietly(session, new CloseStatus(4001, "invalid token"));
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessions.remove(session);
        cancelTimer(session.getId());
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        sessions.remove(session);
        cancelTimer(session.getId());
        closeQuietly(session, CloseStatus.SERVER_ERROR);
    }

    public void broadcast(String json) {
        TextMessage message = new TextMessage(json);
        for (WebSocketSession session : sessions) {
            if (!session.isOpen()) {
                sessions.remove(session);
                continue;
            }
            send(session, message);
        }
    }

    private void send(WebSocketSession session, String json) {
        send(session, new TextMessage(json));
    }

    private void send(WebSocketSession session, TextMessage message) {
        try {
            synchronized (session) {
                if (session.isOpen()) {
                    session.sendMessage(message);
                }
            }
        } catch (IOException | RuntimeException ex) {
            log.debug("WebSocket send failed: {}", ex.getMessage());
            sessions.remove(session);
            closeQuietly(session, CloseStatus.SERVER_ERROR);
        }
    }

    private void closeQuietly(WebSocketSession session, CloseStatus status) {
        try {
            if (session.isOpen()) session.close(status);
        } catch (IOException ignored) {
        }
    }

    private void cancelTimer(String sessionId) {
        ScheduledExecutorService timer = authTimers.remove(sessionId);
        if (timer != null) timer.shutdownNow();
    }
}
