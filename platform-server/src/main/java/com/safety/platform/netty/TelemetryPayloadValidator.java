package com.safety.platform.netty;

import com.fasterxml.jackson.databind.JsonNode;
import com.safety.platform.telemetry.TelemetryMetrics;

public final class TelemetryPayloadValidator {
    private TelemetryPayloadValidator() {}

    public record Result(TelemetryMetrics metrics, long seq, long ts, String error) {
        public boolean valid() { return error == null; }
    }

    public static Result validate(JsonNode data, long serverNow, long skewMs) {
        if (data == null || !data.isObject()) return fail("data 必须是对象");
        JsonNode seqNode = data.get("seq");
        if (seqNode == null || !seqNode.isIntegralNumber() || !seqNode.canConvertToLong() || seqNode.asLong() < 0) {
            return fail("seq 必须是不小于 0 的整数");
        }
        JsonNode tsNode = data.get("ts");
        if (tsNode == null || !tsNode.isIntegralNumber() || !tsNode.canConvertToLong()) {
            return fail("ts 必须是毫秒整数时间戳");
        }
        long ts = tsNode.asLong();
        if (Math.abs(serverNow - ts) > skewMs) {
            return fail("ts 与服务器时间偏差超过允许范围");
        }
        JsonNode metrics = data.get("metrics");
        if (metrics == null || !metrics.isObject()) return fail("metrics 必须是对象");
        Double pm10 = metric(metrics, "pm10", 0, 2000);
        Double noise = metric(metrics, "noise", 20, 150);
        Double temperature = metric(metrics, "temperature", -40, 85);
        Double humidity = metric(metrics, "humidity", 0, 100);
        Double windSpeed = metric(metrics, "windSpeed", 0, 75);
        if (pm10 == null) return fail("pm10 缺失、非数值或超出范围 0～2000");
        if (noise == null) return fail("noise 缺失、非数值或超出范围 20～150");
        if (temperature == null) return fail("temperature 缺失、非数值或超出范围 -40～85");
        if (humidity == null) return fail("humidity 缺失、非数值或超出范围 0～100");
        if (windSpeed == null) return fail("windSpeed 缺失、非数值或超出范围 0～75");
        return new Result(new TelemetryMetrics(pm10, noise, temperature, humidity, windSpeed),
                seqNode.asLong(), ts, null);
    }

    private static Double metric(JsonNode metrics, String field, double min, double max) {
        JsonNode node = metrics.get(field);
        if (node == null || !node.isNumber()) return null;
        double value = node.asDouble();
        if (!Double.isFinite(value) || value < min || value > max) return null;
        return value;
    }

    private static Result fail(String message) {
        return new Result(null, 0, 0, message);
    }
}
