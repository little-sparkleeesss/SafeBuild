package com.safety.vision;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class CameraPollerTest {

    private static final class FakeWorker implements WorkerHandle {
        boolean alive;
        int starts;
        int stops;

        @Override
        public void start() {
            starts++;
            alive = true;
        }

        @Override
        public void stop() {
            stops++;
            alive = false;
        }

        @Override
        public void join(long timeoutMs) {
        }

        @Override
        public boolean isAlive() {
            return alive;
        }
    }

    @FunctionalInterface
    private interface Step {
        List<CameraInfo> run() throws IOException, InterruptedException;
    }

    /** Camera source that runs a scripted sequence of steps, then repeats the last one. */
    private static final class ScriptedSource implements CameraPoller.CameraSource {
        private final Deque<Step> steps = new ArrayDeque<>();
        int calls;

        ScriptedSource(Step... script) {
            for (Step step : script) {
                steps.addLast(step);
            }
        }

        @Override
        public List<CameraInfo> fetchCameras() throws IOException, InterruptedException {
            calls++;
            Step step = steps.size() > 1 ? steps.pollFirst() : steps.peekFirst();
            return step == null ? List.of() : step.run();
        }
    }

    private static CameraInfo cam(String id) {
        return new CameraInfo(id, "Name-" + id, "p1", "Point", "rtmp://rtmp:1935/live/" + id);
    }

    @Test
    void successfulPollReconcilesAndWaitsRefreshInterval() {
        ScriptedSource source = new ScriptedSource(() -> List.of(cam("a")));
        CameraRegistry registry = new CameraRegistry(c -> new FakeWorker());
        CameraPoller poller = new CameraPoller(source, registry, 30_000, 1_000, ms -> { });

        assertTrue(poller.pollOnce());
        assertEquals(Set.of("a"), registry.activeCameraIds());
        assertEquals(30_000, poller.nextDelayMs());
    }

    @Test
    void failureBacksOffExponentiallyUpToRefreshInterval() {
        ScriptedSource source = new ScriptedSource(() -> {
            throw new IOException("backend down");
        });
        CameraRegistry registry = new CameraRegistry(c -> new FakeWorker());
        CameraPoller poller = new CameraPoller(source, registry, 10_000, 100, ms -> { });

        assertFalse(poller.pollOnce());
        assertEquals(100, poller.nextDelayMs());
        assertFalse(poller.pollOnce());
        assertEquals(200, poller.nextDelayMs());
        assertFalse(poller.pollOnce());
        assertEquals(400, poller.nextDelayMs());
        assertFalse(poller.pollOnce());
        assertEquals(800, poller.nextDelayMs());

        CameraPoller capped = new CameraPoller(
                new ScriptedSource(() -> { throw new IOException("down"); }),
                new CameraRegistry(c -> new FakeWorker()),
                1000, 400, ms -> { });
        assertFalse(capped.pollOnce());
        assertEquals(400, capped.nextDelayMs());
        assertFalse(capped.pollOnce());
        assertEquals(800, capped.nextDelayMs());
        assertFalse(capped.pollOnce());
        assertEquals(1000, capped.nextDelayMs());
        assertFalse(capped.pollOnce());
        assertEquals(1000, capped.nextDelayMs());
    }

    @Test
    void retryBaseLargerThanRefreshIsClampedToRefresh() {
        CameraPoller poller = new CameraPoller(
                new ScriptedSource(() -> { throw new IOException("down"); }),
                new CameraRegistry(c -> new FakeWorker()),
                250, 5000, ms -> { });
        assertFalse(poller.pollOnce());
        assertEquals(250, poller.nextDelayMs());
    }

    @Test
    void runBacksOffAndRecoversWithNormalRefresh() {
        ScriptedSource source = new ScriptedSource(
                () -> { throw new IOException("fail-1"); },
                () -> { throw new IOException("fail-2"); },
                () -> List.of(cam("a")));
        CameraRegistry registry = new CameraRegistry(c -> new FakeWorker());
        List<Long> delays = new ArrayList<>();
        AtomicReference<CameraPoller> ref = new AtomicReference<>();
        Sleeper sleeper = ms -> {
            delays.add(ms);
            if (delays.size() >= 3) {
                ref.get().requestStop();
            }
        };
        CameraPoller poller = new CameraPoller(source, registry, 10_000, 100, sleeper);
        ref.set(poller);

        poller.run();

        assertEquals(List.of(100L, 200L, 10_000L), delays);
        assertEquals(3, source.calls);
        assertEquals(Set.of("a"), registry.activeCameraIds());
    }

    @Test
    void fetchFailureKeepsExistingWorkersRunning() {
        List<FakeWorker> created = new ArrayList<>();
        CameraRegistry registry = new CameraRegistry(camera -> {
            FakeWorker w = new FakeWorker();
            created.add(w);
            return w;
        });
        ScriptedSource source = new ScriptedSource(
                () -> List.of(cam("a")),
                () -> { throw new IOException("transient"); },
                () -> List.of(cam("a")));
        List<Long> delays = new ArrayList<>();
        AtomicReference<CameraPoller> ref = new AtomicReference<>();
        Sleeper sleeper = ms -> {
            delays.add(ms);
            if (delays.size() >= 3) {
                ref.get().requestStop();
            }
        };
        CameraPoller poller = new CameraPoller(source, registry, 1000, 100, sleeper);
        ref.set(poller);

        poller.run();

        // success -> 1000ms; failure -> 100ms backoff; success -> 1000ms.
        assertEquals(List.of(1000L, 100L, 1000L), delays);
        assertEquals(1, created.size(), "worker must not be recreated across a transient failure");
        assertEquals(0, created.get(0).stops, "existing worker must keep running on fetch failure");
        assertTrue(created.get(0).alive);
        assertEquals(Set.of("a"), registry.activeCameraIds());
    }

    @Test
    void interruptedFetchRestoresInterruptFlagAndStopsRun() {
        ScriptedSource source = new ScriptedSource(() -> {
            throw new InterruptedException("stop");
        });
        CameraRegistry registry = new CameraRegistry(c -> new FakeWorker());
        List<Long> delays = new ArrayList<>();
        CameraPoller poller = new CameraPoller(source, registry, 1000, 100, ms -> delays.add(ms));

        poller.run();

        assertTrue(Thread.interrupted(), "interrupt flag should be restored");
        assertTrue(delays.isEmpty());
        assertEquals(0, registry.activeCount());
    }
}
