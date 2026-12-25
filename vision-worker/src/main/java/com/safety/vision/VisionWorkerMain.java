package com.safety.vision;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CountDownLatch;

/**
 * Entry point. Polls the backend camera list (or uses CAMERAS_JSON for local tests), runs one
 * CameraWorker per enabled camera, and stops everything cleanly on SIGTERM/SIGINT.
 */
public final class VisionWorkerMain {
    private VisionWorkerMain() {
    }

    public static void main(String[] args) {
        System.setProperty("java.awt.headless", "true");
        Config config;
        try {
            config = Config.fromEnv();
        } catch (RuntimeException e) {
            Log.error("invalid configuration: " + e.getMessage());
            System.exit(2);
            return;
        }
        try {
            run(config);
        } catch (Exception e) {
            Log.error("fatal worker error: " + Log.describe(e));
            System.exit(1);
        }
    }

    static void run(Config config) throws Exception {
        Log.info("vision-worker starting backend=" + config.backendInternalUrl()
                + " infer=" + config.inferUrl()
                + " snapshotDir=" + config.snapshotDir()
                + " snapshotPrefix=" + config.snapshotPublicPrefix()
                + " sampleFps=" + config.sampleFps()
                + " confidence>=" + config.confidenceThreshold()
                + " hits=" + config.hitsRequired()
                + " confirmWindowMs=" + config.confirmWindowMs()
                + " cooldownMs=" + config.cooldownMs());

        List<CameraInfo> staticCameras = null;
        if (config.hasCamerasJson()) {
            staticCameras = CameraListParser.parseStaticOverride(config.camerasJson());
            Log.info("CAMERAS_JSON override set (" + staticCameras.size() + " cameras); backend camera polling disabled");
        }

        try {
            Files.createDirectories(config.snapshotDir());
        } catch (IOException e) {
            Log.warn("cannot create snapshot directory " + config.snapshotDir() + " at startup: " + Log.describe(e));
        }

        BackendClient backendClient = new BackendClient(
                config.backendInternalUrl(),
                config.internalApiToken(),
                config.backendTimeoutMs(),
                config.callbackMaxRetries(),
                config.callbackRetryBaseMs());
        InferenceClient inferenceClient = new InferenceClient(
                config.inferUrl(),
                config.internalApiToken(),
                config.inferTimeoutMs());
        SnapshotWriter snapshotWriter = new SnapshotWriter(config.snapshotDir(), config.snapshotPublicPrefix());
        CameraRegistry registry = new CameraRegistry(
                camera -> new CameraWorker(config, camera, inferenceClient, backendClient, snapshotWriter));
        CameraPoller poller = new CameraPoller(
                backendClient::fetchCameras,
                registry,
                config.cameraRefreshMs(),
                config.reconnectMinMs(),
                Sleeper.DEFAULT);

        Thread mainThread = Thread.currentThread();
        CountDownLatch shutdownLatch = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            Log.info("shutdown requested");
            poller.requestStop();
            mainThread.interrupt();
            registry.stopAll();
            shutdownLatch.countDown();
        }, "vision-worker-shutdown"));

        if (staticCameras != null) {
            registry.reconcile(staticCameras);
            try {
                shutdownLatch.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        } else {
            Log.info("polling camera list every " + config.cameraRefreshMs() + "ms");
            poller.run();
        }
    }
}
