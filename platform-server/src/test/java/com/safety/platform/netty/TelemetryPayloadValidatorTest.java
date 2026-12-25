package com.safety.platform.netty;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TelemetryPayloadValidatorTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private static final long NOW = 1_700_000_000_000L;
    private static final long SKEW = 300_000L;

    private JsonNode data(String json) throws Exception {
        return mapper.readTree(json);
    }

    @Test
    void acceptsValidMetricsAtBoundaries() throws Exception {
        var result = TelemetryPayloadValidator.validate(data("""
                {"seq":0,"ts":1700000000000,"metrics":{"pm10":0,"noise":20,"temperature":-40,"humidity":0,"windSpeed":75},"extra":"ignored"}
                """), NOW, SKEW);
        assertTrue(result.valid());
        assertEquals(0, result.seq());
        assertEquals(0, result.metrics().pm10());
        assertEquals(20, result.metrics().noise());
        assertEquals(-40, result.metrics().temperature());
        assertEquals(0, result.metrics().humidity());
        assertEquals(75, result.metrics().windSpeed());
    }

    @Test
    void rejectsMissingMetric() throws Exception {
        var result = TelemetryPayloadValidator.validate(data("""
                {"seq":1,"ts":1700000000000,"metrics":{"pm10":80,"noise":60,"temperature":25,"humidity":50}}
                """), NOW, SKEW);
        assertFalse(result.valid());
    }

    @Test
    void rejectsOutOfRangeAndNonNumericMetrics() throws Exception {
        assertFalse(TelemetryPayloadValidator.validate(data("""
                {"seq":1,"ts":1700000000000,"metrics":{"pm10":2000.1,"noise":60,"temperature":25,"humidity":50,"windSpeed":3}}
                """), NOW, SKEW).valid());
        assertFalse(TelemetryPayloadValidator.validate(data("""
                {"seq":1,"ts":1700000000000,"metrics":{"pm10":-1,"noise":60,"temperature":25,"humidity":50,"windSpeed":3}}
                """), NOW, SKEW).valid());
        assertFalse(TelemetryPayloadValidator.validate(data("""
                {"seq":1,"ts":1700000000000,"metrics":{"pm10":"80","noise":60,"temperature":25,"humidity":50,"windSpeed":3}}
                """), NOW, SKEW).valid());
        assertFalse(TelemetryPayloadValidator.validate(data("""
                {"seq":1,"ts":1700000000000,"metrics":{"pm10":80,"noise":150.1,"temperature":25,"humidity":50,"windSpeed":3}}
                """), NOW, SKEW).valid());
    }

    @Test
    void rejectsClockSkewOutsideWindow() throws Exception {
        assertTrue(TelemetryPayloadValidator.validate(data("""
                {"seq":1,"ts":1700000300000,"metrics":{"pm10":80,"noise":60,"temperature":25,"humidity":50,"windSpeed":3}}
                """), NOW, SKEW).valid());
        assertFalse(TelemetryPayloadValidator.validate(data("""
                {"seq":1,"ts":1700000300001,"metrics":{"pm10":80,"noise":60,"temperature":25,"humidity":50,"windSpeed":3}}
                """), NOW, SKEW).valid());
        assertFalse(TelemetryPayloadValidator.validate(data("""
                {"seq":1,"ts":1699999699999,"metrics":{"pm10":80,"noise":60,"temperature":25,"humidity":50,"windSpeed":3}}
                """), NOW, SKEW).valid());
    }

    @Test
    void rejectsInvalidSeqAndTs() throws Exception {
        assertFalse(TelemetryPayloadValidator.validate(data("""
                {"seq":-1,"ts":1700000000000,"metrics":{"pm10":80,"noise":60,"temperature":25,"humidity":50,"windSpeed":3}}
                """), NOW, SKEW).valid());
        assertFalse(TelemetryPayloadValidator.validate(data("""
                {"seq":1.5,"ts":1700000000000,"metrics":{"pm10":80,"noise":60,"temperature":25,"humidity":50,"windSpeed":3}}
                """), NOW, SKEW).valid());
        assertFalse(TelemetryPayloadValidator.validate(data("""
                {"seq":1,"ts":"now","metrics":{"pm10":80,"noise":60,"temperature":25,"humidity":50,"windSpeed":3}}
                """), NOW, SKEW).valid());
        assertFalse(TelemetryPayloadValidator.validate(data("null"), NOW, SKEW).valid());
    }
}
