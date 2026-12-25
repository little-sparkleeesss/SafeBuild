package com.safety.vision;

/** Interruptible sleep abstraction; injectable so backoff logic can be tested without waiting. */
@FunctionalInterface
public interface Sleeper {
    Sleeper DEFAULT = Thread::sleep;

    void sleep(long millis) throws InterruptedException;
}
