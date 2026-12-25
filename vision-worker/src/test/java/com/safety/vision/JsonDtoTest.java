package com.safety.vision;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

class JsonDtoTest {

    @Test
    void visionEventSerializesContractFieldsAndTypes() throws Exception {
        VisionEvent event = new VisionEvent(
                "3f1b5a8e-6d1c-4f7e-9a2b-1c2d3e4f5a6b",
                "camera-01",
                1766500000123L,
                "NO_HELMET",
                0.91,
                new int[] {40, 30, 160, 150},
                "/snapshots/3f1b5a8e-6d1c-4f7e-9a2b-1c2d3e4f5a6b.jpg");

        JsonNode node = Json.MAPPER.readTree(Json.toBytes(event));

        Set<String> fields = new TreeSet<>();
        node.fieldNames().forEachRemaining(fields::add);
        assertEquals(Set.of("eventId", "cameraId", "ts", "type", "confidence", "bbox", "snapshotUrl"), fields);
        assertEquals("3f1b5a8e-6d1c-4f7e-9a2b-1c2d3e4f5a6b", node.get("eventId").asText());
        assertEquals("camera-01", node.get("cameraId").asText());
        assertTrue(node.get("ts").isIntegralNumber());
        assertEquals(1766500000123L, node.get("ts").asLong());
        assertEquals("NO_HELMET", node.get("type").asText());
        assertEquals(0.91, node.get("confidence").asDouble(), 1e-9);
        assertTrue(node.get("bbox").isArray());
        assertEquals(4, node.get("bbox").size());
        for (JsonNode coordinate : node.get("bbox")) {
            assertTrue(coordinate.isIntegralNumber(), "bbox must be integer pixel coordinates");
        }
        assertEquals(List.of(40, 30, 160, 150),
                List.of(node.get("bbox").get(0).asInt(), node.get("bbox").get(1).asInt(),
                        node.get("bbox").get(2).asInt(), node.get("bbox").get(3).asInt()));
        assertEquals("/snapshots/3f1b5a8e-6d1c-4f7e-9a2b-1c2d3e4f5a6b.jpg", node.get("snapshotUrl").asText());
    }

    @Test
    void parsesInferResponseWithUnknownFields() throws Exception {
        String json = "{\"detections\":[{\"label\":\"NO_HELMET\",\"score\":0.91,\"bbox\":[120,80,180,170],\"extra\":1},"
                + "{\"label\":\"HELMET\",\"score\":0.99,\"bbox\":[1,2,3,4]}],\"model\":\"demo\"}";
        InferResponse response = Json.MAPPER.readValue(json, InferResponse.class);
        assertEquals(2, response.detections().size());
        Detection first = response.detections().get(0);
        assertEquals("NO_HELMET", first.label());
        assertEquals(0.91, first.score());
        assertArrayEquals(new double[] {120, 80, 180, 170}, first.bbox());
        assertEquals("HELMET", response.detections().get(1).label());
    }

    @Test
    void parsesVisionEventResponseVariants() throws Exception {
        VisionEventResponse created = Json.MAPPER.readValue(
                "{\"result\":\"CREATED\",\"alarmId\":\"alarm-1\",\"extra\":true}", VisionEventResponse.class);
        assertEquals("CREATED", created.result());
        assertEquals("alarm-1", created.alarmId());

        VisionEventResponse duplicate = Json.MAPPER.readValue(
                "{\"result\":\"DUPLICATE\",\"alarmId\":null}", VisionEventResponse.class);
        assertEquals("DUPLICATE", duplicate.result());
        assertNull(duplicate.alarmId());

        VisionEventResponse suppressed = Json.MAPPER.readValue("{\"result\":\"SUPPRESSED\"}", VisionEventResponse.class);
        assertEquals("SUPPRESSED", suppressed.result());
        assertNull(suppressed.alarmId());
    }

    @Test
    void parsesCameraListResponse() throws Exception {
        String json = "{\"items\":[{\"id\":\"c1\",\"name\":\"Gate\",\"pointId\":\"p1\",\"pointName\":\"Main Gate\","
                + "\"pullUrl\":\"rtmp://rtmp:1935/live/c1\",\"unknown\":\"ignored\"}],\"total\":1}";
        CameraListResponse response = Json.MAPPER.readValue(json, CameraListResponse.class);
        assertEquals(1, response.total());
        CameraInfo camera = response.items().get(0);
        assertEquals("c1", camera.id());
        assertEquals("Gate", camera.name());
        assertEquals("p1", camera.pointId());
        assertEquals("Main Gate", camera.pointName());
        assertEquals("rtmp://rtmp:1935/live/c1", camera.pullUrl());
    }

    @Test
    void malformedJsonIsRejected() {
        assertThrows(Exception.class, () -> Json.MAPPER.readValue("{not-json", InferResponse.class));
    }

    @Test
    void lenientCameraValidationSkipsBadEntriesAndDuplicates() {
        List<CameraInfo> raw = List.of(
                new CameraInfo("c1", "One", "p1", "P1", "rtmp://rtmp/live/c1"),
                new CameraInfo("", "Blank", "p1", "P1", "rtmp://rtmp/live/x"),
                new CameraInfo("c2", "Two", "p1", "P1", "  "),
                new CameraInfo("c1", "Dup", "p1", "P1", "rtmp://rtmp/live/c1"),
                new CameraInfo("c3", "Three", "p1", "P1", "rtmp://rtmp/live/c3"));
        List<CameraInfo> valid = CameraListParser.validate(raw, false);
        assertEquals(2, valid.size());
        assertEquals("c1", valid.get(0).id());
        assertEquals("c3", valid.get(1).id());
    }

    @Test
    void logSafeUrlRedactsQueryString() {
        assertEquals("rtmp://rtmp:1935/live/c1", Log.safeUrl("rtmp://rtmp:1935/live/c1"));
        assertEquals("rtmp://rtmp:1935/live/c1?<redacted>", Log.safeUrl("rtmp://rtmp:1935/live/c1?key=secret"));
        assertFalse(Log.safeUrl("rtmp://h/x?key=secret").contains("secret"));
    }
}
