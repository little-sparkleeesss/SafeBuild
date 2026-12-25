package com.safety.vision;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;

/**
 * Client for the internal Flask inference service: POST /v1/infer with a JPEG body and
 * optional X-Internal-Token, returning the raw detection list.
 */
public final class InferenceClient {
    private final HttpClient http;
    private final URI inferUri;
    private final String token;
    private final long timeoutMs;

    public InferenceClient(String inferUrl, String token, long timeoutMs) {
        this.inferUri = URI.create(inferUrl);
        this.token = token;
        this.timeoutMs = timeoutMs;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.max(1, Math.min(timeoutMs, 5000))))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /**
     * Submits one JPEG frame for inference. Throws IOException on timeout, transport error,
     * non-2xx status or malformed response so the caller can warn and skip this frame.
     */
    public List<Detection> detect(byte[] jpegBytes) throws IOException, InterruptedException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(inferUri)
                .timeout(Duration.ofMillis(timeoutMs))
                .header("Content-Type", "image/jpeg")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(jpegBytes));
        if (token != null && !token.isBlank()) {
            builder.header(BackendClient.TOKEN_HEADER, token);
        }

        HttpResponse<byte[]> response;
        try {
            response = http.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
        } catch (HttpTimeoutException e) {
            throw new IOException("infer request timed out after " + timeoutMs + "ms", e);
        }

        int status = response.statusCode();
        byte[] body = response.body();
        if (status < 200 || status >= 300) {
            throw new HttpStatusException(status, "infer", HttpStatusException.excerpt(body));
        }

        InferResponse parsed;
        try {
            parsed = Json.MAPPER.readValue(body, InferResponse.class);
        } catch (IOException e) {
            throw new IOException("infer response malformed JSON: " + Log.describe(e), e);
        }
        if (parsed == null || parsed.detections() == null) {
            throw new IOException("infer response missing detections");
        }
        return parsed.detections();
    }
}
