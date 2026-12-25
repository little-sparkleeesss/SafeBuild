package com.safety.vision;

/** Lifecycle handle for one camera worker thread; allows CameraRegistry to be tested with fakes. */
public interface WorkerHandle {
    void start();

    void stop();

    void join(long timeoutMs) throws InterruptedException;

    boolean isAlive();
}
