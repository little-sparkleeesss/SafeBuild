package com.safety.platform.camera;

import com.safety.platform.config.AppProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

@Component
public class CameraControlClient {
    private static final Logger log = LoggerFactory.getLogger(CameraControlClient.class);
    private final AppProperties properties;
    private final HttpClient httpClient;

    public CameraControlClient(AppProperties properties) {
        this.properties = properties;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
    }

    public void dropPublisher(String cameraId) {
        try {
            String url = properties.getCamera().getNginxControlUrl() + "/drop/publisher?app=live&name="
                    + URLEncoder.encode(cameraId, StandardCharsets.UTF_8);
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(2)).GET().build();
            HttpResponse<Void> response = httpClient.send(request, HttpResponse.BodyHandlers.discarding());
            log.info("Requested rtmp drop publisher for camera {} -> HTTP {}", cameraId, response.statusCode());
        } catch (Exception ex) {
            log.warn("Failed to request rtmp drop publisher for camera {}: {}", cameraId, ex.getMessage());
        }
    }

    /**
     * Returns active publisher stream names under the "live" application, or empty if RTMP stat is unreachable.
     */
    public Optional<Set<String>> fetchActivePublishers() {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(properties.getCamera().getNginxStatUrl()))
                    .timeout(Duration.ofSeconds(2)).GET().build();
            HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() != 200) {
                return Optional.empty();
            }
            try (InputStream body = response.body()) {
                DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                try {
                    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
                } catch (Exception ignored) {
                }
                factory.setExpandEntityReferences(false);
                Document doc = factory.newDocumentBuilder().parse(body);
                NodeList apps = doc.getElementsByTagName("application");
                Set<String> active = new HashSet<>();
                for (int i = 0; i < apps.getLength(); i++) {
                    Element app = (Element) apps.item(i);
                    if (!"live".equals(childText(app, "name"))) continue;
                    NodeList streams = app.getElementsByTagName("stream");
                    for (int j = 0; j < streams.getLength(); j++) {
                        Element stream = (Element) streams.item(j);
                        String name = childText(stream, "name");
                        // 只有存在发布者（<publishing/>）才算在线；仅剩播放客户端（如 Worker 拉流）不算。
                        boolean publishing = stream.getElementsByTagName("publishing").getLength() > 0;
                        if (publishing && name != null && !name.isBlank()) active.add(name);
                    }
                }
                return Optional.of(active);
            }
        } catch (Exception ex) {
            log.debug("RTMP stat unavailable: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    private static String childText(Element parent, String tag) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node node = children.item(i);
            if (node.getNodeType() == Node.ELEMENT_NODE && tag.equals(node.getNodeName())) {
                return node.getTextContent();
            }
        }
        return null;
    }
}
