package com.safety.vision;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class BackendClientTest {
    private static final String TOKEN = "internal-secret-token";

    private HttpServer server;
    private ExecutorService executor;
    private int port;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        executor = Executors.newCachedThreadPool();
        server.setExecutor(executor);
        port = server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
        if (executor != null) {
            executor.shutdownNow();
        }
    }

    private String baseUrl() {
        return "http://127.0.0.1:" + port;
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
        exchange.close();
    }

    private static VisionEvent sampleEvent() {
        return new VisionEvent(
                "evt-1234",
                "cam-1",
                1766500000000L,
                "NO_HELMET",
                0.91,
                new int[] {40, 30, 160, 150},
                "/snapshots/evt-1234.jpg");
    }

    @Test
    void fetchCamerasSendsTokenAndParsesValidItems() throws Exception {
        AtomicReference<String> seenToken = new AtomicReference<>();
        AtomicReference<String> seenMethod = new AtomicReference<>();
        server.createContext("/internal/v1/cameras", exchange -> {
            seenToken.set(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            seenMethod.set(exchange.getRequestMethod());
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, "{\"items\":["
                    + "{\"id\":\"c1\",\"name\":\"Gate\",\"pointId\":\"p1\",\"pointName\":\"Main Gate\","
                    + "\"pullUrl\":\"rtmp://rtmp:1935/live/c1\",\"extra\":\"x\"},"
                    + "{\"id\":\"c2\",\"name\":\"Yard\",\"pointId\":\"p2\",\"pointName\":\"Yard\","
                    + "\"pullUrl\":\"rtmp://rtmp:1935/live/c2\"},"
                    + "{\"id\":\"c1\",\"name\":\"Dup\",\"pullUrl\":\"rtmp://rtmp:1935/live/dup\"},"
                    + "{\"id\":\"bad\",\"pullUrl\":\" \"}"
                    + "],\"total\":4}");
        });
        server.start();

        BackendClient client = new BackendClient(baseUrl(), TOKEN, 2000);
        List<CameraInfo> cameras = client.fetchCameras();

        assertEquals("GET", seenMethod.get());
        assertEquals(TOKEN, seenToken.get());
        assertEquals(2, cameras.size());
        assertEquals("c1", cameras.get(0).id());
        assertEquals("Gate", cameras.get(0).name());
        assertEquals("Main Gate", cameras.get(0).pointName());
        assertEquals("rtmp://rtmp:1935/live/c1", cameras.get(0).pullUrl());
        assertEquals("c2", cameras.get(1).id());
    }

    @Test
    void fetchCamerasFailsOnHttpErrorMalformedOrMissingItems() {
        AtomicReference<String> mode = new AtomicReference<>("500");
        server.createContext("/internal/v1/cameras", exchange -> {
            exchange.getRequestBody().readAllBytes();
            switch (mode.get()) {
                case "500" -> respond(exchange, 500, "{\"message\":\"boom\"}");
                case "bad-json" -> respond(exchange, 200, "not-json");
                case "missing-items" -> respond(exchange, 200, "{\"total\":0}");
                default -> respond(exchange, 200, "{\"items\":[]}");
            }
        });
        server.start();

        BackendClient client = new BackendClient(baseUrl(), TOKEN, 2000);

        mode.set("500");
        HttpStatusException httpError = assertThrows(HttpStatusException.class, client::fetchCameras);
        assertEquals(500, httpError.statusCode());
        assertFalse(httpError.getMessage().contains(TOKEN), "token must never appear in errors/logs");

        mode.set("bad-json");
        IOException malformed = assertThrows(IOException.class, client::fetchCameras);
        assertTrue(malformed.getMessage().contains("malformed"));

        mode.set("missing-items");
        IOException missing = assertThrows(IOException.class, client::fetchCameras);
        assertTrue(missing.getMessage().contains("missing items"));
    }

    @Test
    void submitEventRetriesWithBackoffAndReusesEventId() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> seenToken = new AtomicReference<>();
        AtomicReference<String> seenContentType = new AtomicReference<>();
        List<String> bodies = Collections.synchronizedList(new ArrayList<>());
        server.createContext("/internal/v1/vision-events", exchange -> {
            seenToken.set(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            seenContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            int call = calls.incrementAndGet();
            if (call <= 2) {
                respond(exchange, 503, "{\"message\":\"busy\"}");
            } else {
                respond(exchange, 200, "{\"result\":\"CREATED\",\"alarmId\":\"alarm-77\"}");
            }
        });
        server.start();

        BackendClient client = new BackendClient(baseUrl(), TOKEN, 2000);
        List<Long> slept = new ArrayList<>();
        Sleeper fakeSleeper = slept::add;

        VisionEventResponse response = client.submitEvent(sampleEvent(), fakeSleeper);

        assertEquals("CREATED", response.result());
        assertEquals("alarm-77", response.alarmId());
        assertEquals(3, calls.get());
        assertEquals(List.of(500L, 1000L), slept);
        assertEquals(TOKEN, seenToken.get());
        assertEquals("application/json", seenContentType.get());
        assertEquals(3, bodies.size());
        String firstBody = bodies.get(0);
        for (String body : bodies) {
            assertEquals(firstBody, body, "retries must resend the identical payload");
        }
        JsonNode node = Json.MAPPER.readTree(firstBody);
        assertEquals("evt-1234", node.get("eventId").asText());
        assertEquals("cam-1", node.get("cameraId").asText());
        assertEquals("NO_HELMET", node.get("type").asText());
        assertEquals("/snapshots/evt-1234.jpg", node.get("snapshotUrl").asText());
    }

    @Test
    void submitEventGivesUpAfterThreeRetries() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        List<String> bodies = Collections.synchronizedList(new ArrayList<>());
        server.createContext("/internal/v1/vision-events", exchange -> {
            bodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            calls.incrementAndGet();
            respond(exchange, 500, "{\"message\":\"down\"}");
        });
        server.start();

        BackendClient client = new BackendClient(baseUrl(), TOKEN, 2000);
        List<Long> slept = new ArrayList<>();

        HttpStatusException error = assertThrows(
                HttpStatusException.class, () -> client.submitEvent(sampleEvent(), slept::add));

        assertEquals(500, error.statusCode());
        assertEquals(4, calls.get(), "1 initial attempt + 3 retries");
        assertEquals(List.of(500L, 1000L, 2000L), slept);
        assertEquals(4, bodies.size());
        for (String body : bodies) {
            assertEquals("evt-1234", Json.MAPPER.readTree(body).get("eventId").asText());
        }
    }

    @Test
    void submitEventAcceptsAny2xxEvenWithUnparsableOrEmptyBody() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        server.createContext("/internal/v1/vision-events", exchange -> {
            exchange.getRequestBody().readAllBytes();
            int call = calls.incrementAndGet();
            if (call == 1) {
                respond(exchange, 202, "OK");
            } else {
                byte[] empty = new byte[0];
                exchange.sendResponseHeaders(204, -1);
                exchange.close();
            }
        });
        server.start();

        BackendClient client = new BackendClient(baseUrl(), TOKEN, 2000);
        List<Long> slept = new ArrayList<>();

        VisionEventResponse first = client.submitEvent(sampleEvent(), slept::add);
        assertEquals("UNKNOWN", first.result());
        VisionEventResponse second = client.submitEvent(sampleEvent(), slept::add);
        assertEquals("UNKNOWN", second.result());
        assertEquals(2, calls.get());
        assertTrue(slept.isEmpty());
    }

    @Test
    void interruptedBackoffStopsRetryingAndPropagatesInterrupt() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        server.createContext("/internal/v1/vision-events", exchange -> {
            exchange.getRequestBody().readAllBytes();
            calls.incrementAndGet();
            respond(exchange, 500, "{\"message\":\"down\"}");
        });
        server.start();

        BackendClient client = new BackendClient(baseUrl(), TOKEN, 2000);
        Sleeper interrupting = ms -> {
            throw new InterruptedException("shutdown");
        };

        assertThrows(InterruptedException.class, () -> client.submitEvent(sampleEvent(), interrupting));
        assertEquals(1, calls.get());
    }
}
