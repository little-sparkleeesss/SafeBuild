package com.safety.platform.netty;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.safety.platform.command.CommandDispatcher;
import com.safety.platform.config.AppProperties;
import com.safety.platform.device.DeviceEntity;
import com.safety.platform.device.DeviceService;
import com.safety.platform.telemetry.IngestOutcome;
import com.safety.platform.telemetry.IngestionService;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.timeout.IdleStateEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

public class DeviceChannelHandler extends SimpleChannelInboundHandler<JsonNode> {
    private static final Logger log = LoggerFactory.getLogger(DeviceChannelHandler.class);
    private static final Pattern REQUEST_ID = Pattern.compile("[A-Za-z0-9_.-]{1,64}");

    private final AppProperties properties;
    private final DeviceService deviceService;
    private final DeviceSessionRegistry sessionRegistry;
    private final IngestionService ingestionService;
    private final CommandDispatcher commandDispatcher;
    private final ObjectMapper objectMapper;

    private boolean authenticated;
    private String deviceId;
    private String deviceType;
    private ScheduledFuture<?> authTimeout;

    public DeviceChannelHandler(AppProperties properties, DeviceService deviceService,
                                DeviceSessionRegistry sessionRegistry, IngestionService ingestionService,
                                CommandDispatcher commandDispatcher, ObjectMapper objectMapper) {
        this.properties = properties;
        this.deviceService = deviceService;
        this.sessionRegistry = sessionRegistry;
        this.ingestionService = ingestionService;
        this.commandDispatcher = commandDispatcher;
        this.objectMapper = objectMapper;
    }

    @Override
    public void channelActive(ChannelHandlerContext ctx) {
        authTimeout = ctx.executor().schedule(() -> {
            if (!authenticated) {
                log.debug("Auth timeout, closing connection {}", ctx.channel().remoteAddress());
                ctx.close();
            }
        }, properties.getNetty().getAuthTimeoutSeconds(), TimeUnit.SECONDS);
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, JsonNode root) {
        String requestId = root.path("requestId").isTextual() ? root.path("requestId").asText() : "";
        String type = root.path("type").isTextual() ? root.path("type").asText() : null;
        if (!root.has("version") || !root.get("version").isIntegralNumber()) {
            ack(ctx, requestId, DeviceFrames.CODE_INVALID_MESSAGE, "version 缺失或非法", null);
            return;
        }
        if (root.get("version").asInt() != 1) {
            ack(ctx, requestId, DeviceFrames.CODE_UNSUPPORTED, "不支持的协议版本", null);
            return;
        }
        if (type == null || type.isBlank()) {
            ack(ctx, requestId, DeviceFrames.CODE_INVALID_MESSAGE, "type 缺失或非法", null);
            return;
        }
        if (!REQUEST_ID.matcher(requestId).matches()) {
            ack(ctx, requestId, DeviceFrames.CODE_INVALID_MESSAGE, "requestId 缺失或格式非法", null);
            return;
        }
        if (!authenticated) {
            if (!"AUTH".equals(type)) {
                log.warn("Unauthenticated frame type={} from {}, closing", type, ctx.channel().remoteAddress());
                ackAndClose(ctx, requestId, DeviceFrames.CODE_UNAUTHENTICATED, "请先认证", null);
                return;
            }
            handleAuth(ctx, requestId, DeviceFrames.data(root));
            return;
        }
        switch (type) {
            case "AUTH" -> handleReAuth(ctx, requestId, DeviceFrames.data(root));
            case "PING" -> {
                deviceService.touchLastActive(deviceId, System.currentTimeMillis());
                ctx.writeAndFlush(DeviceFrames.pong(objectMapper, requestId));
            }
            case "TELEMETRY" -> handleTelemetry(ctx, requestId, DeviceFrames.data(root));
            case "STATE" -> handleState(ctx, requestId, DeviceFrames.data(root));
            case "COMMAND_ACK" -> handleCommandAck(ctx, requestId, DeviceFrames.data(root));
            case "COMMAND" -> ack(ctx, requestId, DeviceFrames.CODE_INVALID_COMMAND, "设备不应发送 COMMAND", null);
            default -> ack(ctx, requestId, DeviceFrames.CODE_UNSUPPORTED, "不支持的消息类型: " + type, null);
        }
    }

    private void handleAuth(ChannelHandlerContext ctx, String requestId, JsonNode data) {
        if (data == null || !data.isObject() || !DeviceFrames.isText(data, "deviceId")
                || !DeviceFrames.isText(data, "secret")) {
            ack(ctx, requestId, DeviceFrames.CODE_INVALID_MESSAGE, "AUTH 需要 deviceId 与 secret", null);
            return;
        }
        String requestedId = data.get("deviceId").asText();
        String secret = data.get("secret").asText();
        if (!deviceService.verifyTcpSecret(requestedId, secret)) {
            log.warn("Device authentication failed for deviceId={}", requestedId);
            ackAndClose(ctx, requestId, DeviceFrames.CODE_UNAUTHENTICATED, "认证失败", null);
            return;
        }
        DeviceEntity device = deviceService.findForAuth(requestedId);
        if (device == null) {
            ackAndClose(ctx, requestId, DeviceFrames.CODE_UNAUTHENTICATED, "设备不可用", null);
            return;
        }
        this.authenticated = true;
        this.deviceId = device.getId();
        this.deviceType = device.getType();
        if (authTimeout != null) authTimeout.cancel(false);
        sessionRegistry.register(deviceId, ctx.channel());
        deviceService.updateRuntimeStatus(deviceId, DeviceService.STATUS_ONLINE);
        log.info("Device authenticated deviceId={} type={}", deviceId, deviceType);
        ack(ctx, requestId, DeviceFrames.CODE_OK, "ok", null);
    }

    private void handleReAuth(ChannelHandlerContext ctx, String requestId, JsonNode data) {
        if (data == null || !data.isObject() || !DeviceFrames.isText(data, "deviceId")
                || !DeviceFrames.isText(data, "secret")) {
            ack(ctx, requestId, DeviceFrames.CODE_INVALID_MESSAGE, "AUTH 需要 deviceId 与 secret", null);
            return;
        }
        String requestedId = data.get("deviceId").asText();
        String secret = data.get("secret").asText();
        if (!requestedId.equals(deviceId) || !deviceService.verifyTcpSecret(requestedId, secret)) {
            ackAndClose(ctx, requestId, DeviceFrames.CODE_UNAUTHENTICATED, "认证失败", null);
            return;
        }
        ack(ctx, requestId, DeviceFrames.CODE_OK, "ok", null);
    }

    private void handleTelemetry(ChannelHandlerContext ctx, String requestId, JsonNode data) {
        if (!DeviceService.TYPE_ENV_SENSOR.equals(deviceType)) {
            ack(ctx, requestId, DeviceFrames.CODE_UNSUPPORTED, "该设备类型不支持遥测上报", null);
            return;
        }
        DeviceEntity current = deviceService.findForAuth(deviceId);
        if (current == null) {
            ackAndClose(ctx, requestId, DeviceFrames.CODE_UNAUTHENTICATED, "设备已停用或不存在", null);
            return;
        }
        long now = System.currentTimeMillis();
        TelemetryPayloadValidator.Result validation =
                TelemetryPayloadValidator.validate(data, now, properties.getAlarm().getTsSkewMs());
        if (!validation.valid()) {
            ack(ctx, requestId, DeviceFrames.CODE_INVALID_MESSAGE, validation.error(), null);
            return;
        }
        try {
            IngestOutcome outcome = ingestionService.ingest(deviceId, current.getPointId(), requestId,
                    validation.seq(), validation.ts(), validation.metrics());
            if (outcome.createdAlarm() != null) {
                log.info("Dust alarm created alarmId={} pointId={} requestId={}",
                        outcome.createdAlarm().getId(), current.getPointId(), requestId);
            } else if (outcome.duplicate()) {
                log.debug("Duplicate telemetry requestId={} deviceId={}", requestId, deviceId);
            }
            ack(ctx, requestId, DeviceFrames.CODE_OK, "ok", null);
        } catch (Exception ex) {
            log.error("Telemetry persistence failed deviceId={} requestId={}: {}", deviceId, requestId, ex.getMessage());
            ack(ctx, requestId, DeviceFrames.CODE_TEMPORARILY_UNAVAILABLE, "服务暂时不可用，请重试", null);
        }
    }

    private void handleState(ChannelHandlerContext ctx, String requestId, JsonNode data) {
        if (!DeviceService.TYPE_SPRINKLER.equals(deviceType)) {
            ack(ctx, requestId, DeviceFrames.CODE_UNSUPPORTED, "该设备类型不支持 STATE", null);
            return;
        }
        String state = data != null && data.path("state").isTextual() ? data.path("state").asText() : null;
        if (!DeviceService.ACTUATOR_IDLE.equals(state) && !DeviceService.ACTUATOR_SPRAYING.equals(state)) {
            ack(ctx, requestId, DeviceFrames.CODE_INVALID_MESSAGE, "state 必须为 IDLE 或 SPRAYING", null);
            return;
        }
        deviceService.updateActuatorState(deviceId, state, System.currentTimeMillis());
        ack(ctx, requestId, DeviceFrames.CODE_OK, "ok", null);
    }

    private void handleCommandAck(ChannelHandlerContext ctx, String requestId, JsonNode data) {
        if (!DeviceService.TYPE_SPRINKLER.equals(deviceType)) {
            ack(ctx, requestId, DeviceFrames.CODE_UNSUPPORTED, "该设备类型不支持 COMMAND_ACK", null);
            return;
        }
        if (data == null || !data.isObject() || !data.path("accepted").isBoolean()) {
            ack(ctx, requestId, DeviceFrames.CODE_INVALID_MESSAGE, "COMMAND_ACK 需要 accepted 布尔字段", null);
            return;
        }
        boolean accepted = data.path("accepted").asBoolean();
        String reason = data.path("reason").isTextual() ? data.path("reason").asText() : null;
        deviceService.touchLastActive(deviceId, System.currentTimeMillis());
        commandDispatcher.handleCommandAck(requestId, accepted, reason);
        ack(ctx, requestId, DeviceFrames.CODE_OK, "ok", null);
    }

    private void ack(ChannelHandlerContext ctx, String requestId, int code, String message, Object data) {
        ctx.writeAndFlush(DeviceFrames.ack(objectMapper, requestId, code, message, data));
    }

    private void ackAndClose(ChannelHandlerContext ctx, String requestId, int code, String message, Object data) {
        ctx.writeAndFlush(DeviceFrames.ack(objectMapper, requestId, code, message, data))
                .addListener(ChannelFutureListener.CLOSE);
    }

    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
        if (evt instanceof IdleStateEvent) {
            log.info("Connection idle timeout, closing deviceId={}", deviceId);
            ctx.close();
            return;
        }
        super.userEventTriggered(ctx, evt);
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        if (authTimeout != null) authTimeout.cancel(false);
        if (authenticated) {
            String removed = sessionRegistry.removeIfCurrent(ctx.channel());
            if (removed != null) {
                deviceService.updateRuntimeStatus(removed, DeviceService.STATUS_OFFLINE);
                log.info("Device disconnected deviceId={}", removed);
            }
        }
        sessionRegistry.forgetChannel(ctx.channel());
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        log.debug("TCP channel error deviceId={}: {}", deviceId, cause.toString());
        ctx.close();
    }
}
