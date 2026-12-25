package com.safety.platform.camera;

import com.safety.platform.config.AppProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CameraControlClientTest {
    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private String startServer(int status, String body) throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/stat", exchange -> {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/stat";
    }

    private CameraControlClient clientFor(String statUrl) {
        AppProperties properties = new AppProperties();
        properties.getCamera().setNginxStatUrl(statUrl);
        return new CameraControlClient(properties);
    }

    @Test
    void onlyStreamsWithPublisherAreActive() throws Exception {
        String xml = """
                <?xml version="1.0" encoding="utf-8" ?>
                <rtmp><server><application><name>live</name><live>
                  <stream>
                    <name>cam-publishing</name>
                    <client><id>1</id><publishing/><active/></client>
                    <publishing/>
                  </stream>
                  <stream>
                    <name>cam-play-only</name>
                    <client><id>2</id><active/></client>
                  </stream>
                </live></application></server></rtmp>
                """;
        CameraControlClient client = clientFor(startServer(200, xml));
        Optional<Set<String>> active = client.fetchActivePublishers();
        assertTrue(active.isPresent());
        assertEquals(Set.of("cam-publishing"), active.get());
    }

    @Test
    void ignoresOtherApplications() throws Exception {
        String xml = """
                <rtmp><server><application><name>other</name><live>
                  <stream><name>cam-x</name><publishing/></stream>
                </live></application></server></rtmp>
                """;
        CameraControlClient client = clientFor(startServer(200, xml));
        assertEquals(Optional.of(Set.of()), client.fetchActivePublishers());
    }

    @Test
    void unreachableOrErrorReturnsEmpty() throws Exception {
        CameraControlClient client = clientFor(startServer(503, "unavailable"));
        assertEquals(Optional.empty(), client.fetchActivePublishers());
    }
}
