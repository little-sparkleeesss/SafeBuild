package com.safety.vision;

import java.util.ArrayDeque;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * Confirms a dangerous behavior when at least {@code hitsRequired} hits fall inside a sliding
 * window of {@code windowMs}, with a per-camera cooldown of {@code cooldownMs} between
 * confirmations.
 *
 * <p>Semantics:
 * <ul>
 *   <li>Hits are stored as timestamps. A hit at {@code t} stays in the window while
 *       {@code now - t <= windowMs}.</li>
 *   <li>On confirmation the sliding window is cleared and {@code lastConfirmedAt = now}.</li>
 *   <li>Hits arriving during the cooldown are ignored, so after the cooldown ends a fresh set
 *       of {@code hitsRequired} hits inside the window is required.</li>
 * </ul>
 * Not tied to wall-clock time: all methods accept explicit millisecond timestamps (and the
 * no-arg variant uses the injectable clock), which keeps tests deterministic.
 */
public final class HitConfirmer {
    private final long windowMs;
    private final int hitsRequired;
    private final long cooldownMs;
    private final LongSupplier clock;
    private final ArrayDeque<Long> hitTimestamps = new ArrayDeque<>();
    private Long lastConfirmedAt;

    public HitConfirmer(long windowMs, int hitsRequired, long cooldownMs) {
        this(windowMs, hitsRequired, cooldownMs, System::currentTimeMillis);
    }

    public HitConfirmer(long windowMs, int hitsRequired, long cooldownMs, LongSupplier clock) {
        if (windowMs <= 0) {
            throw new IllegalArgumentException("windowMs must be > 0");
        }
        if (hitsRequired < 1) {
            throw new IllegalArgumentException("hitsRequired must be >= 1");
        }
        if (cooldownMs < 0) {
            throw new IllegalArgumentException("cooldownMs must be >= 0");
        }
        this.windowMs = windowMs;
        this.hitsRequired = hitsRequired;
        this.cooldownMs = cooldownMs;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Records a hit at the current clock time. */
    public synchronized boolean recordHit() {
        return recordHit(clock.getAsLong());
    }

    /**
     * Records a hit at {@code nowMs} and returns true when this hit completes a confirmation
     * inside the window and outside the cooldown.
     */
    public synchronized boolean recordHit(long nowMs) {
        if (lastConfirmedAt != null && nowMs - lastConfirmedAt < cooldownMs) {
            // Still cooling down: ignore hits entirely so a fresh set is required afterwards.
            return false;
        }
        long cutoff = nowMs - windowMs;
        while (!hitTimestamps.isEmpty() && hitTimestamps.peekFirst() < cutoff) {
            hitTimestamps.pollFirst();
        }
        hitTimestamps.addLast(nowMs);
        if (hitTimestamps.size() >= hitsRequired) {
            lastConfirmedAt = nowMs;
            hitTimestamps.clear();
            return true;
        }
        return false;
    }

    public synchronized Long lastConfirmedAt() {
        return lastConfirmedAt;
    }

    public synchronized int hitsInWindow() {
        return hitTimestamps.size();
    }

    public synchronized void reset() {
        hitTimestamps.clear();
        lastConfirmedAt = null;
    }
}
