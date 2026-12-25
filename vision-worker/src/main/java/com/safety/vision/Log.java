package com.safety.vision;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * Minimal timestamped logger (UTC, one line per record). Keeps the worker free of a
 * logging framework; callers are responsible for never passing tokens in messages.
 */
public final class Log {
    private static final DateTimeFormatter TS =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

    private Log() {
    }

    public static void info(String message) {
        emit("INFO", message, false);
    }

    public static void warn(String message) {
        emit("WARN", message, true);
    }

    public static void error(String message) {
        emit("ERROR", message, true);
    }

    public static void error(String message, Throwable t) {
        emit("ERROR", message + ": " + describe(t), true);
    }

    public static void warn(String message, Throwable t) {
        emit("WARN", message + ": " + describe(t), true);
    }

    /** Short, single-line description of a failure (class name + message, never a stack trace). */
    public static String describe(Throwable t) {
        if (t == null) {
            return "unknown";
        }
        String msg = t.getMessage();
        if (msg == null || msg.isBlank()) {
            msg = "";
        } else {
            msg = msg.replace('\r', ' ').replace('\n', ' ').trim();
            if (msg.length() > 300) {
                msg = msg.substring(0, 300) + "...";
            }
        }
        return t.getClass().getSimpleName() + (msg.isEmpty() ? "" : ": " + msg);
    }

    /** Strips any query string from a URL before logging it (defensive against embedded keys). */
    public static String safeUrl(String url) {
        if (url == null) {
            return "null";
        }
        int q = url.indexOf('?');
        return q < 0 ? url : url.substring(0, q) + "?<redacted>";
    }

    private static void emit(String level, String message, boolean stderr) {
        String line = TS.format(Instant.now()) + " " + level + " " + message;
        synchronized (Log.class) {
            if (stderr) {
                System.err.println(line);
            } else {
                System.out.println(line);
            }
        }
    }
}
