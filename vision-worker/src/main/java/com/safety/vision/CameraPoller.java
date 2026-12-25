package com.safety.vision;

import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Periodically fetches the camera list from the backend and reconciles the registry.
 * On fetch failure existing workers are kept untouched and retrying backs off
 * exponentially (retryBaseMs, 2*base, ... capped at refreshMs); after a success the normal
 * refresh interval resumes.
 */
public final class CameraPoller {
    @FunctionalInterface
    public interface CameraSource {
        List<CameraInfo> fetchCameras() throws IOException, InterruptedException;
    }

    private final CameraSource source;
    private final CameraRegistry registry;
    private final long refreshMs;
    private final long retryBaseMs;
    private final Sleeper sleeper;
    private final AtomicBoolean running = new AtomicBoolean(true);

    private int consecutiveFailures;
    private boolean lastFailed = true; // first cycle is not delayed

    public CameraPoller(CameraSource source, CameraRegistry registry, long refreshMs, long retryBaseMs, Sleeper sleeper) {
        this.source = Objects.requireNonNull(source, "source");
        this.registry = Objects.requireNonNull(registry, "registry");
        if (refreshMs <= 0) {
            throw new IllegalArgumentException("refreshMs must be > 0");
        }
        if (retryBaseMs <= 0) {
            throw new IllegalArgumentException("retryBaseMs must be > 0");
        }
        this.refreshMs = refreshMs;
        this.retryBaseMs = Math.min(retryBaseMs, refreshMs);
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
    }

    public void requestStop() {
        running.set(false);
    }

    /**
     * Performs one fetch + reconcile cycle. Returns true on success. Failure keeps existing
     * workers and increments the failure counter used by {@link #nextDelayMs()}.
     */
    public synchronized boolean pollOnce() {
        try {
            List<CameraInfo> cameras = source.fetchCameras();
            if (cameras == null) {
                throw new IOException("camera source returned null list");
            }
            registry.reconcile(cameras);
            if (consecutiveFailures > 0) {
                Log.info("camera list fetch recovered after " + consecutiveFailures + " failure(s); cameras=" + cameras.size());
            }
            consecutiveFailures = 0;
            lastFailed = false;
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            lastFailed = true;
            return false;
        } catch (Exception e) {
            consecutiveFailures++;
            lastFailed = true;
            Log.warn("camera list fetch failed consecutive=" + consecutiveFailures
                    + " keepingWorkers=" + registry.activeCount()
                    + " cause=" + Log.describe(e));
            return false;
        }
    }

    /** Delay before the next fetch: refreshMs on success, exponential backoff on failure. */
    public synchronized long nextDelayMs() {
        if (!lastFailed) {
            return refreshMs;
        }
        int exp = Math.min(Math.max(consecutiveFailures - 1, 0), 20);
        long delay = retryBaseMs;
        for (int i = 0; i < exp && delay < refreshMs; i++) {
            if (delay > refreshMs / 2) {
                delay = refreshMs;
                break;
            }
            delay *= 2;
        }
        return Math.max(1L, Math.min(refreshMs, delay));
    }

    /** Runs poll cycles until {@link #requestStop()} or thread interruption. */
    public void run() {
        while (running.get() && !Thread.currentThread().isInterrupted()) {
            pollOnce();
            if (!running.get() || Thread.currentThread().isInterrupted()) {
                break;
            }
            long delay = nextDelayMs();
            try {
                sleeper.sleep(delay);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        Log.info("camera poller stopped");
    }
}
