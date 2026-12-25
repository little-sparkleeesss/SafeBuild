package com.safety.platform.netty;

import com.fasterxml.jackson.databind.JsonNode;

public class Envelope {
    private int version = 1;
    private String type;
    private String requestId;
    private JsonNode data;

    public Envelope() {}

    public Envelope(int version, String type, String requestId, JsonNode data) {
        this.version = version;
        this.type = type;
        this.requestId = requestId;
        this.data = data;
    }

    public int getVersion() { return version; }
    public void setVersion(int version) { this.version = version; }
    public String getType() { return type; }
    public void setType(String type) { this.type = type; }
    public String getRequestId() { return requestId; }
    public void setRequestId(String requestId) { this.requestId = requestId; }
    public JsonNode getData() { return data; }
    public void setData(JsonNode data) { this.data = data; }
}
