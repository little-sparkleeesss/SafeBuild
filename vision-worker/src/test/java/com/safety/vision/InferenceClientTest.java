package com.safety.vision;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class InferenceClientTest {
    private static final String TOKEN = "flask-internal-token";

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

    private String inferUrl() {
        return "http://127.0.0.1:" + port + "/v1/infer";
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

    @Test
    void sendsJpegWithTokenAndParsesDetections() throws Exception {
        AtomicReference<String> method = new AtomicReference<>();
        AtomicReference<String> contentType = new AtomicReference<>();
        AtomicReference<String> token = new AtomicReference<>();
        AtomicReference<byte[]> received = new AtomicReference<>();
        server.createContext("/v1/infer", exchange -> {
            method.set(exchange.getRequestMethod());
            contentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            token.set(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            received.set(exchange.getRequestBody().readAllBytes());
            respond(exchange, 200, "{\"detections\":["
                    + "{\"label\":\"NO_HELMET\",\"score\":0.91,\"bbox\":[120,80,180,170],\"raw\":\"no safety hat\"},"
                    + "{\"label\":\"HELMET\",\"score\":0.55,\"bbox\":[1,2,3,4]}],\"model\":\"demo\"}");
        });
        server.start();

        byte[] jpeg = new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3, (byte) 0xFF, (byte) 0xD9};
        InferenceClient client = new InferenceClient(inferUrl(), TOKEN, 2000);
        List<Detection> detections = client.detect(jpeg);

        assertEquals("POST", method.get());
        assertEquals("image/jpeg", contentType.get());
        assertEquals(TOKEN, token.get());
        assertArrayEquals(jpeg, received.get());
        assertEquals(2, detections.size());
        assertEquals("NO_HELMET", detections.get(0).label());
        assertEquals(0.91, detections.get(0).score());
        assertArrayEquals(new double[] {120, 80, 180, 170}, detections.get(0).bbox());
        assertEquals("HELMET", detections.get(1).label());
    }

    @Test
    void omitsTokenHeaderWhenTokenBlank() throws Exception {
        AtomicReference<String> token = new AtomicReference<>("unset");
        server.createContext("/v1/infer", exchange -> {
            token.set(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, "{\"detections\":[]}");
        });
        server.start();

        InferenceClient client = new InferenceClient(inferUrl(), "  ", 2000);
        List<Detection> detections = client.detect(new byte[] {1, 2, 3});
        assertTrue(detections.isEmpty());
        assertNull(token.get());
    }

    @Test
    void failsOnNon2xxStatus() throws Exception {
        server.createContext("/v1/infer", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 503, "{\"error\":\"model loading\"}");
        });
        server.start();

        InferenceClient client = new InferenceClient(inferUrl(), TOKEN, 2000);
        HttpStatusException error = assertThrows(HttpStatusException.class, () -> client.detect(new byte[] {1}));
        assertEquals(503, error.statusCode());
        assertTrue(error.getMessage().contains("infer"));
    }

    @Test
    void failsOnMalformedJsonOrMissingDetections() throws Exception {
        AtomicReference<String> body = new AtomicReference<>("not-json");
        server.createContext("/v1/infer", exchange -> {
            exchange.getRequestBody().readAllBytes();
            respond(exchange, 200, body.get());
        });
        server.start();

        InferenceClient client = new InferenceClient(inferUrl(), TOKEN, 2000);
        IOException malformed = assertThrows(IOException.class, () -> client.detect(new byte[] {1}));
        assertTrue(malformed.getMessage().contains("malformed"));

        body.set("{\"model\":\"x\"}");
        IOException missing = assertThrows(IOException.class, () -> client.detect(new byte[] {1}));
        assertTrue(missing.getMessage().contains("missing detections"));
    }

    @Test
    void timesOutWhenInferenceIsSlow() throws Exception {
        server.createContext("/v1/infer", exchange -> {
            try {
                exchange.getRequestBody().readAllBytes();
                Thread.sleep(1000);
                respond(exchange, 200, "{\"detections\":[]}");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (IOException ignored) {
                // Client already closed the connection.
            }
        });
        server.start();

        InferenceClient client = new InferenceClient(inferUrl(), TOKEN, 150);
        long start = System.nanoTime();
        IOException error = assertThrows(IOException.class, () -> client.detect(new byte[] {1}));
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        assertTrue(error.getMessage().contains("timed out"), "message was: " + error.getMessage());
        assertTrue(elapsedMs < 900, "timeout should abort well before server sleeps 1000ms, took " + elapsedMs + "ms");
    }
}
