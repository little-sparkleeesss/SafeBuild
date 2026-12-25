package com.safety.vision;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * Internal backend client: camera list polling and vision-event callbacks, both protected by
 * X-Internal-Token. The token is only ever placed in the request header, never logged.
 */
public final class BackendClient {
    public static final String TOKEN_HEADER = "X-Internal-Token";
    public static final int DEFAULT_CALLBACK_MAX_RETRIES = 3;
    public static final long DEFAULT_CALLBACK_RETRY_BASE_MS = 500L;

    private final HttpClient http;
    private final String baseUrl;
    private final String token;
    private final long timeoutMs;
    private final int callbackMaxRetries;
    private final long callbackRetryBaseMs;

    public BackendClient(String baseUrl, String token, long timeoutMs) {
        this(baseUrl, token, timeoutMs, DEFAULT_CALLBACK_MAX_RETRIES, DEFAULT_CALLBACK_RETRY_BASE_MS);
    }

    public BackendClient(String baseUrl, String token, long timeoutMs, int callbackMaxRetries, long callbackRetryBaseMs) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new IllegalArgumentException("baseUrl must not be blank");
        }
        if (timeoutMs <= 0) {
            throw new IllegalArgumentException("timeoutMs must be > 0");
        }
        if (callbackMaxRetries < 0) {
            throw new IllegalArgumentException("callbackMaxRetries must be >= 0");
        }
        if (callbackRetryBaseMs < 0) {
            throw new IllegalArgumentException("callbackRetryBaseMs must be >= 0");
        }
        String url = baseUrl.trim();
        while (url.length() > 1 && url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        this.baseUrl = url;
        this.token = token;
        this.timeoutMs = timeoutMs;
        this.callbackMaxRetries = callbackMaxRetries;
        this.callbackRetryBaseMs = callbackRetryBaseMs;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.max(1, Math.min(timeoutMs, 5000))))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    /** Fetches enabled cameras from GET /internal/v1/cameras. */
    public List<CameraInfo> fetchCameras() throws IOException, InterruptedException {
        HttpRequest request = newRequest("/internal/v1/cameras")
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<byte[]> response = send(request, "camera list request");
        int status = response.statusCode();
        byte[] body = response.body();
        if (status < 200 || status >= 300) {
            throw new HttpStatusException(status, "camera list request", HttpStatusException.excerpt(body));
        }
        CameraListResponse parsed;
        try {
            parsed = Json.MAPPER.readValue(body, CameraListResponse.class);
        } catch (IOException e) {
            throw new IOException("camera list response malformed JSON: " + Log.describe(e), e);
        }
        if (parsed == null || parsed.items() == null) {
            throw new IOException("camera list response missing items");
        }
        return CameraListParser.validate(parsed.items(), false);
    }

    /**
     * Posts one vision event, retrying up to {@code callbackMaxRetries} times with exponential
     * backoff (base, 2*base, 4*base, ...). All attempts reuse the same eventId and payload.
     * Any 2xx response counts as success. The last IOException is rethrown if every attempt fails.
     */
    public VisionEventResponse submitEvent(VisionEvent event, Sleeper sleeper) throws IOException, InterruptedException {
        Objects.requireNonNull(event, "event");
        Objects.requireNonNull(sleeper, "sleeper");
        int totalAttempts = callbackMaxRetries + 1;
        IOException lastFailure = null;
        for (int attempt = 0; attempt < totalAttempts; attempt++) {
            try {
                return postEventOnce(event);
            } catch (IOException e) {
                lastFailure = e;
                if (attempt == totalAttempts - 1) {
                    break;
                }
                long delay = callbackRetryBaseMs * (1L << Math.min(attempt, 20));
                Log.warn("vision-event delivery failed eventId=" + event.eventId()
                        + " cameraId=" + event.cameraId()
                        + " attempt=" + (attempt + 1) + "/" + totalAttempts
                        + " retryInMs=" + delay
                        + " cause=" + Log.describe(e));
                if (delay > 0) {
                    sleeper.sleep(delay);
                }
            }
        }
        throw lastFailure;
    }

    /** Single attempt to POST /internal/v1/vision-events. */
    public VisionEventResponse postEventOnce(VisionEvent event) throws IOException, InterruptedException {
        byte[] payload = Json.toBytes(event);
        HttpRequest request = newRequest("/internal/v1/vision-events")
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
                .build();
        HttpResponse<byte[]> response = send(request, "vision-event callback");
        int status = response.statusCode();
        byte[] body = response.body();
        if (status < 200 || status >= 300) {
            throw new HttpStatusException(status, "vision-event callback", HttpStatusException.excerpt(body));
        }
        if (body == null || body.length == 0) {
            return new VisionEventResponse("UNKNOWN", null);
        }
        try {
            VisionEventResponse parsed = Json.MAPPER.readValue(body, VisionEventResponse.class);
            return parsed != null ? parsed : new VisionEventResponse("UNKNOWN", null);
        } catch (IOException e) {
            Log.warn("vision-event callback eventId=" + event.eventId()
                    + " returned HTTP " + status + " with unparsable body; treating as accepted");
            return new VisionEventResponse("UNKNOWN", null);
        }
    }

    private HttpRequest.Builder newRequest(String path) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofMillis(timeoutMs));
        if (token != null && !token.isBlank()) {
            builder.header(TOKEN_HEADER, token);
        }
        return builder;
    }

    private HttpResponse<byte[]> send(HttpRequest request, String context) throws IOException, InterruptedException {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (HttpTimeoutException e) {
            throw new IOException(context + " timed out after " + timeoutMs + "ms", e);
        }
    }
}
