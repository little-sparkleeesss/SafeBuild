package com.safety.platform.netty;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

public final class DeviceFrames {
    public static final int CODE_OK = 0;
    public static final int CODE_INVALID_MESSAGE = 1001;
    public static final int CODE_UNAUTHENTICATED = 1002;
    public static final int CODE_UNSUPPORTED = 1003;
    public static final int CODE_INVALID_COMMAND = 1004;
    public static final int CODE_TEMPORARILY_UNAVAILABLE = 2001;

    private DeviceFrames() {}

    public static Envelope ack(ObjectMapper mapper, String requestId, int code, String message, Object data) {
        ObjectNode payload = mapper.createObjectNode();
        payload.put("code", code);
        payload.put("message", message == null ? "" : message);
        if (data != null) {
            payload.set("data", mapper.valueToTree(data));
        }
        return new Envelope(1, "ACK", requestId, payload);
    }

    public static Envelope pong(ObjectMapper mapper, String requestId) {
        return new Envelope(1, "PONG", requestId, mapper.createObjectNode());
    }

    public static boolean isText(JsonNode node, String field) {
        return node.has(field) && node.get(field).isTextual();
    }

    public static JsonNode data(JsonNode root) {
        JsonNode data = root.get("data");
        return data == null || data.isNull() ? null : data;
    }
}
