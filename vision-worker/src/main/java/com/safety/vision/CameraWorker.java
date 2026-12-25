package com.safety.vision;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bytedeco.ffmpeg.global.avutil;
import org.bytedeco.javacv.FFmpegFrameGrabber;
import org.bytedeco.javacv.FFmpegLogCallback;
import org.bytedeco.javacv.Frame;
import org.bytedeco.javacv.Java2DFrameConverter;

/**
 * One camera worker thread: pulls the RTMP stream with FFmpegFrameGrabber, drains frames
 * continuously and processes at most SAMPLE_FPS (wall-clock gated), calls Flask inference,
 * confirms NO_HELMET via HitConfirmer, writes an annotated snapshot and submits the event
 * to the backend with retries.
 */
public final class CameraWorker implements WorkerHandle {
    static final String EVENT_TYPE = "NO_HELMET";
    static final int MAX_CONSECUTIVE_EMPTY_READS = 5;
    static final long MAX_INFER_BACKOFF_MS = 10_000L;
    static final float INFER_JPEG_QUALITY = 0.85f;
    private static final AtomicBoolean FFMPEG_LOGGING_CONFIGURED = new AtomicBoolean(false);

    /** Best NO_HELMET detection of a frame after rounding/clamping to the frame. */
    public record BestHit(double score, int[] bbox) {
    }

    private final Config config;
    private final CameraInfo camera;
    private final InferenceClient inferenceClient;
    private final BackendClient backendClient;
    private final SnapshotWriter snapshotWriter;
    private final HitConfirmer hitConfirmer;
    private final Clock clock;
    private final Sleeper sleeper;
    private final Thread thread;
    private volatile boolean stopRequested;
    private volatile boolean started;

    public CameraWorker(
            Config config,
            CameraInfo camera,
            InferenceClient inferenceClient,
            BackendClient backendClient,
            SnapshotWriter snapshotWriter) {
        this(config, camera, inferenceClient, backendClient, snapshotWriter, Clock.systemUTC(), Sleeper.DEFAULT);
    }

    public CameraWorker(
            Config config,
            CameraInfo camera,
            InferenceClient inferenceClient,
            BackendClient backendClient,
            SnapshotWriter snapshotWriter,
            Clock clock,
            Sleeper sleeper) {
        this.config = Objects.requireNonNull(config, "config");
        this.camera = Objects.requireNonNull(camera, "camera");
        this.inferenceClient = Objects.requireNonNull(inferenceClient, "inferenceClient");
        this.backendClient = Objects.requireNonNull(backendClient, "backendClient");
        this.snapshotWriter = Objects.requireNonNull(snapshotWriter, "snapshotWriter");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
        this.hitConfirmer = new HitConfirmer(config.confirmWindowMs(), config.hitsRequired(), config.cooldownMs(), clock::millis);
        this.thread = new Thread(this::runLoop, "camera-" + camera.id());
        this.thread.setDaemon(true);
    }

    public String cameraId() {
        return camera.id();
    }

    @Override
    public synchronized void start() {
        if (started) {
            throw new IllegalStateException("camera worker already started: " + camera.id());
        }
        started = true;
        thread.start();
    }

    @Override
    public void stop() {
        stopRequested = true;
        thread.interrupt();
    }

    @Override
    public void join(long timeoutMs) throws InterruptedException {
        if (started) {
            thread.join(timeoutMs);
        }
    }

    @Override
    public boolean isAlive() {
        return thread.isAlive();
    }

    private static void configureFfmpegLogging() {
        if (FFMPEG_LOGGING_CONFIGURED.compareAndSet(false, true)) {
            try {
                // Keep FFmpeg/libavformat output to real errors; routine stream info and
                // reconnect notices are logged concisely by this worker instead.
                FFmpegLogCallback.set();
                FFmpegLogCallback.setLevel(avutil.AV_LOG_ERROR);
            } catch (Throwable ignored) {
                // Logging verbosity is best-effort; stream handling does not depend on it.
            }
        }
    }

    private void runLoop() {
        Log.info("camera=" + camera.id() + " worker starting name=" + camera.name()
                + " pullUrl=" + Log.safeUrl(camera.pullUrl()));
        configureFfmpegLogging();
        SnapshotWriter.warmUp();
        long sampleGapMs = config.sampleIntervalMs();
        try (Java2DFrameConverter converter = new Java2DFrameConverter()) {
            int reconnectAttempt = 0;
            int consecutiveInferFailures = 0;
            long nextSampleAt = 0L;
            while (!stopRequested && !Thread.currentThread().isInterrupted()) {
                FFmpegFrameGrabber grabber = null;
                try {
                    grabber = createGrabber(camera.pullUrl());
                    grabber.start();
                    reconnectAttempt = 0;
                    Log.info("camera=" + camera.id() + " stream connected");

                    int consecutiveEmptyReads = 0;

                    while (!stopRequested && !Thread.currentThread().isInterrupted()) {
                        Frame frame = grabber.grabImage();
                        if (frame == null) {
                            consecutiveEmptyReads++;
                            if (consecutiveEmptyReads >= MAX_CONSECUTIVE_EMPTY_READS) {
                                Log.warn("camera=" + camera.id() + " stream ended after " + consecutiveEmptyReads + " empty reads");
                                break;
                            }
                            continue;
                        }
                        consecutiveEmptyReads = 0;

                        // Wall-clock sampling gate: frames between samples are drained and discarded.
                        long now = clock.millis();
                        if (now < nextSampleAt) {
                            continue;
                        }
                        long sampleStart = now;
                        nextSampleAt = sampleStart + sampleGapMs;

                        BufferedImage image;
                        try {
                            image = converter.getBufferedImage(frame);
                        } catch (RuntimeException e) {
                            Log.warn("camera=" + camera.id() + " frame conversion failed: " + Log.describe(e));
                            continue;
                        }
                        if (image == null || image.getWidth() <= 0 || image.getHeight() <= 0) {
                            Log.warn("camera=" + camera.id() + " frame conversion produced no image");
                            continue;
                        }

                        byte[] jpeg;
                        try {
                            jpeg = SnapshotWriter.encodeJpeg(image, INFER_JPEG_QUALITY);
                        } catch (IOException | RuntimeException e) {
                            Log.warn("camera=" + camera.id() + " JPEG encode failed: " + Log.describe(e));
                            continue;
                        }

                        List<Detection> detections;
                        try {
                            detections = inferenceClient.detect(jpeg);
                            if (consecutiveInferFailures > 0) {
                                Log.info("camera=" + camera.id() + " inference recovered after "
                                        + consecutiveInferFailures + " failed call(s)");
                            }
                            consecutiveInferFailures = 0;
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            break;
                        } catch (IOException | RuntimeException e) {
                            consecutiveInferFailures++;
                            long backoffMs = inferBackoffMs(sampleGapMs, consecutiveInferFailures);
                            nextSampleAt = clock.millis() + backoffMs;
                            Log.warn("camera=" + camera.id() + " inference failed consecutive=" + consecutiveInferFailures
                                    + " nextSampleInMs=" + backoffMs + " cause=" + Log.describe(e));
                            continue;
                        }

                        long decisionAt = clock.millis();
                        BestHit best = findBestHit(detections, image.getWidth(), image.getHeight());
                        if (best != null && hitConfirmer.recordHit(decisionAt)) {
                            confirmAndPublish(image, best, decisionAt);
                        }
                    }
                } catch (Exception e) {
                    if (stopRequested || Thread.currentThread().isInterrupted()) {
                        break;
                    }
                    Log.warn("camera=" + camera.id() + " stream error: " + Log.describe(e));
                } catch (LinkageError e) {
                    if (stopRequested || Thread.currentThread().isInterrupted()) {
                        break;
                    }
                    Log.error("camera=" + camera.id() + " native library error: " + Log.describe(e));
                } finally {
                    closeGrabber(grabber);
                }

                if (stopRequested || Thread.currentThread().isInterrupted()) {
                    break;
                }
                long delayMs = nextReconnectDelay(reconnectAttempt);
                reconnectAttempt++;
                Log.info("camera=" + camera.id() + " reconnecting in " + delayMs + "ms (attempt=" + reconnectAttempt + ")");
                try {
                    sleeper.sleep(delayMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        } catch (Throwable t) {
            if (!stopRequested) {
                Log.error("camera=" + camera.id() + " worker crashed unexpectedly: " + Log.describe(t));
            }
        }
        Log.info("camera=" + camera.id() + " worker stopped");
    }

    FFmpegFrameGrabber createGrabber(String pullUrl) {
        FFmpegFrameGrabber grabber = new FFmpegFrameGrabber(pullUrl);
        if (isRtmp(pullUrl)) {
            grabber.setOption("rtmp_live", "live");
            // Network read/write timeout in microseconds so a stalled RTMP peer cannot hang the worker.
            grabber.setOption("rw_timeout", String.valueOf(config.rtmpTimeoutMs() * 1000L));
        }
        return grabber;
    }

    private static boolean isRtmp(String url) {
        if (url == null) {
            return false;
        }
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.startsWith("rtmp://") || lower.startsWith("rtmps://");
    }

    /**
     * Selects the highest-score NO_HELMET detection with score >= CONFIDENCE_THRESHOLD and a
     * usable box, rounded and clamped to the frame. Returns null when there is no hit.
     */
    BestHit findBestHit(List<Detection> detections, int width, int height) {
        if (detections == null || detections.isEmpty()) {
            return null;
        }
        BestHit best = null;
        for (Detection detection : detections) {
            if (detection == null || !EVENT_TYPE.equals(detection.label())) {
                continue;
            }
            double score = detection.score();
            if (!Double.isFinite(score) || score < config.confidenceThreshold()) {
                continue;
            }
            if (!BboxUtil.isValid(detection.bbox())) {
                continue;
            }
            int[] clamped = BboxUtil.clampToImage(detection.bbox(), width, height);
            if (!BboxUtil.isNonEmpty(clamped)) {
                continue;
            }
            if (best == null || score > best.score()) {
                best = new BestHit(score, clamped);
            }
        }
        return best;
    }

    private void confirmAndPublish(BufferedImage image, BestHit best, long confirmedAt) {
        String eventId = UUID.randomUUID().toString();
        String snapshotUrl = snapshotWriter.snapshotUrl(eventId);
        Log.info("camera=" + camera.id() + " event confirmed eventId=" + eventId
                + " score=" + String.format(Locale.ROOT, "%.2f", best.score())
                + " bbox=" + Arrays.toString(best.bbox()));

        try {
            Path written = snapshotWriter.writeAnnotated(image, best.bbox(), best.score(), eventId);
            Log.info("camera=" + camera.id() + " snapshot written eventId=" + eventId + " path=" + written);
        } catch (IOException | RuntimeException e) {
            Log.error("camera=" + camera.id() + " snapshot write failed eventId=" + eventId
                    + " snapshotDir=" + snapshotWriter.snapshotDir()
                    + " cause=" + Log.describe(e) + "; event not submitted");
            return;
        }

        VisionEvent event = new VisionEvent(
                eventId,
                camera.id(),
                confirmedAt,
                EVENT_TYPE,
                best.score(),
                best.bbox(),
                snapshotUrl);
        try {
            VisionEventResponse response = backendClient.submitEvent(event, sleeper);
            Log.info("camera=" + camera.id() + " event delivered eventId=" + eventId
                    + " result=" + (response == null ? "null" : response.result())
                    + " alarmId=" + (response == null ? null : response.alarmId()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Log.warn("camera=" + camera.id() + " event delivery interrupted eventId=" + eventId);
        } catch (IOException | RuntimeException e) {
            Log.error("camera=" + camera.id() + " event delivery failed after retries eventId=" + eventId
                    + " cause=" + Log.describe(e));
        }
    }

    /** Exponential backoff between inferred frames after consecutive inference failures. */
    static long inferBackoffMs(long sampleGapMs, int consecutiveFailures) {
        int shift = Math.min(Math.max(consecutiveFailures - 1, 0), 20);
        long multiplier = 1L << shift;
        long gap;
        if (sampleGapMs > MAX_INFER_BACKOFF_MS / multiplier) {
            gap = MAX_INFER_BACKOFF_MS;
        } else {
            gap = Math.min(MAX_INFER_BACKOFF_MS, sampleGapMs * multiplier);
        }
        return Math.max(1L, gap);
    }

    /** Exponential reconnect backoff in [reconnectMinMs, reconnectMaxMs] with jitter. */
    long nextReconnectDelay(int attempt) {
        long min = config.reconnectMinMs();
        long max = config.reconnectMaxMs();
        int exp = Math.min(Math.max(attempt, 0), 20);
        long shift = 1L << exp;
        long base;
        if (min > max / shift) {
            base = max;
        } else {
            base = Math.min(max, min * shift);
        }
        double factor = 0.8 + 0.4 * ThreadLocalRandom.current().nextDouble();
        long jittered = Math.round(base * factor);
        return Math.max(min, Math.min(max, Math.max(1L, jittered)));
    }

    private void closeGrabber(FFmpegFrameGrabber grabber) {
        if (grabber == null) {
            return;
        }
        try {
            grabber.stop();
        } catch (Exception ignored) {
            // Best effort release; the stream may already be broken.
        }
        try {
            grabber.release();
        } catch (Exception ignored) {
            // Best effort release.
        }
    }
}
