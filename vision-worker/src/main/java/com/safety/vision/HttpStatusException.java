package com.safety.vision;

import java.io.IOException;

/** Non-2xx HTTP response from an internal service. Carries only the status and a body excerpt. */
public class HttpStatusException extends IOException {
    private final int statusCode;

    public HttpStatusException(int statusCode, String context, String bodyExcerpt) {
        super(context + " HTTP " + statusCode + (bodyExcerpt == null || bodyExcerpt.isBlank() ? "" : " body=" + bodyExcerpt));
        this.statusCode = statusCode;
    }

    public int statusCode() {
        return statusCode;
    }

    /** Truncates and flattens a response body so it is safe for a single-line log message. */
    public static String excerpt(byte[] body) {
        if (body == null || body.length == 0) {
            return "";
        }
        int len = Math.min(body.length, 200);
        String text = new String(body, 0, len, java.nio.charset.StandardCharsets.UTF_8)
                .replace('\r', ' ').replace('\n', ' ').trim();
        return body.length > len ? text + "..." : text;
    }
}
