package com.safety.vision;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Owns camera worker threads and reconciles them against the desired camera list:
 * starts workers for new ids, stops workers for removed ids, and restarts a worker when its
 * pullUrl changes. Metadata-only changes are kept without interrupting the stream.
 */
public final class CameraRegistry {
    @FunctionalInterface
    public interface WorkerFactory {
        WorkerHandle create(CameraInfo camera);
    }

    private static final class Entry {
        CameraInfo info;
        final WorkerHandle handle;

        Entry(CameraInfo info, WorkerHandle handle) {
            this.info = info;
            this.handle = handle;
        }
    }

    private final WorkerFactory factory;
    private final long stopJoinTimeoutMs;
    private final Map<String, Entry> workers = new LinkedHashMap<>();

    public CameraRegistry(WorkerFactory factory) {
        this(factory, 2000L);
    }

    public CameraRegistry(WorkerFactory factory, long stopJoinTimeoutMs) {
        this.factory = Objects.requireNonNull(factory, "factory");
        this.stopJoinTimeoutMs = Math.max(0L, stopJoinTimeoutMs);
    }

    /** Reconciles running workers with {@code desiredCameras}. */
    public synchronized void reconcile(List<CameraInfo> desiredCameras) {
        Map<String, CameraInfo> desired = new LinkedHashMap<>();
        if (desiredCameras != null) {
            for (CameraInfo camera : desiredCameras) {
                if (camera != null && camera.id() != null) {
                    desired.put(camera.id(), camera);
                }
            }
        }

        Iterator<Map.Entry<String, Entry>> it = workers.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Entry> mapEntry = it.next();
            String id = mapEntry.getKey();
            Entry entry = mapEntry.getValue();
            CameraInfo want = desired.get(id);
            if (want == null) {
                Log.info("registry: stopping camera=" + id + " reason=removed-or-disabled");
                stopWorker(entry.handle);
                it.remove();
            } else if (!Objects.equals(want.pullUrl(), entry.info.pullUrl())) {
                Log.info("registry: restarting camera=" + id + " reason=pullUrl-changed");
                stopWorker(entry.handle);
                it.remove();
            } else {
                entry.info = want; // name/point metadata only; keep the stream running
            }
        }

        for (CameraInfo camera : desired.values()) {
            if (workers.containsKey(camera.id())) {
                continue;
            }
            WorkerHandle handle;
            try {
                handle = factory.create(camera);
            } catch (RuntimeException e) {
                Log.error("registry: failed to create worker camera=" + camera.id() + " cause=" + Log.describe(e));
                continue;
            }
            if (handle == null) {
                continue;
            }
            try {
                handle.start();
                workers.put(camera.id(), new Entry(camera, handle));
                Log.info("registry: started camera=" + camera.id() + " name=" + camera.name());
            } catch (RuntimeException e) {
                Log.error("registry: failed to start worker camera=" + camera.id() + " cause=" + Log.describe(e));
                try {
                    handle.stop();
                } catch (RuntimeException ignored) {
                    // Best effort.
                }
            }
        }
    }

    /** Stops and joins all running workers. */
    public synchronized void stopAll() {
        for (Map.Entry<String, Entry> e : workers.entrySet()) {
            Log.info("registry: stopping camera=" + e.getKey() + " reason=shutdown");
            stopWorker(e.getValue().handle);
        }
        workers.clear();
    }

    public synchronized int activeCount() {
        return workers.size();
    }

    public synchronized Set<String> activeCameraIds() {
        return Set.copyOf(workers.keySet());
    }

    private void stopWorker(WorkerHandle handle) {
        try {
            handle.stop();
        } catch (RuntimeException e) {
            Log.warn("worker stop failed: " + Log.describe(e));
        }
        try {
            handle.join(stopJoinTimeoutMs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Log.warn("interrupted while waiting for worker to stop");
        }
        if (handle.isAlive()) {
            Log.warn("worker did not stop within " + stopJoinTimeoutMs + "ms (daemon thread left running)");
        }
    }
}
