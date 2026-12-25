package com.safety.vision;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CameraRegistryTest {

    static class FakeWorker implements WorkerHandle {
        final CameraInfo camera;
        int starts;
        int stops;
        int joins;
        long lastJoinTimeout = -1;
        boolean alive;

        FakeWorker(CameraInfo camera) {
            this.camera = camera;
        }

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
            joins++;
            lastJoinTimeout = timeoutMs;
        }

        @Override
        public boolean isAlive() {
            return alive;
        }
    }

    private static CameraInfo cam(String id, String pullUrl) {
        return new CameraInfo(id, "Name-" + id, "p1", "Point", pullUrl);
    }

    @Test
    void startsNewWorkersAndKeepsUnchangedOnes() {
        List<FakeWorker> created = new ArrayList<>();
        CameraRegistry registry = new CameraRegistry(camera -> {
            FakeWorker w = new FakeWorker(camera);
            created.add(w);
            return w;
        }, 1234);

        registry.reconcile(List.of(cam("a", "rtmp://x/live/a"), cam("b", "rtmp://x/live/b")));
        assertEquals(2, registry.activeCount());
        assertEquals(Set.of("a", "b"), registry.activeCameraIds());
        assertEquals(2, created.size());
        assertTrue(created.stream().allMatch(w -> w.starts == 1 && w.alive));

        FakeWorker workerA = created.get(0);
        FakeWorker workerB = created.get(1);

        // "a" unchanged; "b" removed; "c" added.
        registry.reconcile(List.of(cam("a", "rtmp://x/live/a"), cam("c", "rtmp://x/live/c")));
        assertEquals(Set.of("a", "c"), registry.activeCameraIds());
        assertEquals(1, workerA.starts, "unchanged worker must not be restarted");
        assertEquals(0, workerA.stops);
        assertEquals(1, workerB.stops);
        assertEquals(1, workerB.joins);
        assertEquals(1234, workerB.lastJoinTimeout);
        assertFalse(workerB.alive);
        assertEquals(3, created.size());
        assertEquals("c", created.get(2).camera.id());
        assertEquals(1, created.get(2).starts);
    }

    @Test
    void restartsWorkerWhenPullUrlChanges() {
        List<FakeWorker> created = new ArrayList<>();
        CameraRegistry registry = new CameraRegistry(camera -> {
            FakeWorker w = new FakeWorker(camera);
            created.add(w);
            return w;
        });

        registry.reconcile(List.of(cam("a", "rtmp://x/live/a-old")));
        FakeWorker first = created.get(0);
        registry.reconcile(List.of(cam("a", "rtmp://x/live/a-new")));

        assertEquals(2, created.size());
        assertEquals(1, first.stops, "old stream worker must be stopped");
        assertEquals("rtmp://x/live/a-new", created.get(1).camera.pullUrl());
        assertEquals(1, created.get(1).starts);
        assertEquals(Set.of("a"), registry.activeCameraIds());
        assertEquals(1, registry.activeCount());
    }

    @Test
    void metadataOnlyChangeDoesNotRestartWorker() {
        List<FakeWorker> created = new ArrayList<>();
        CameraRegistry registry = new CameraRegistry(camera -> {
            FakeWorker w = new FakeWorker(camera);
            created.add(w);
            return w;
        });

        registry.reconcile(List.of(new CameraInfo("a", "Old Name", "p1", "P1", "rtmp://x/live/a")));
        FakeWorker worker = created.get(0);
        registry.reconcile(List.of(new CameraInfo("a", "New Name", "p2", "P2", "rtmp://x/live/a")));

        assertEquals(1, created.size());
        assertEquals(0, worker.stops);
        assertEquals(1, registry.activeCount());
    }

    @Test
    void stopAllStopsAndJoinsEveryWorker() {
        List<FakeWorker> created = new ArrayList<>();
        CameraRegistry registry = new CameraRegistry(camera -> {
            FakeWorker w = new FakeWorker(camera);
            created.add(w);
            return w;
        });

        registry.reconcile(List.of(cam("a", "rtmp://x/live/a"), cam("b", "rtmp://x/live/b")));
        registry.stopAll();

        assertEquals(0, registry.activeCount());
        assertTrue(created.stream().allMatch(w -> w.stops == 1 && w.joins == 1 && !w.alive));
        // Reconcile after shutdown starts fresh workers.
        registry.reconcile(List.of(cam("a", "rtmp://x/live/a")));
        assertEquals(1, registry.activeCount());
        assertEquals(3, created.size());
    }

    @Test
    void reconcilesToEmptyListStopsAllWorkers() {
        List<FakeWorker> created = new ArrayList<>();
        CameraRegistry registry = new CameraRegistry(camera -> {
            FakeWorker w = new FakeWorker(camera);
            created.add(w);
            return w;
        });
        registry.reconcile(List.of(cam("a", "rtmp://x/live/a")));
        registry.reconcile(List.of());
        assertEquals(0, registry.activeCount());
        assertEquals(1, created.get(0).stops);
    }

    @Test
    void factoryOrStartFailureDoesNotBreakOtherCameras() {
        List<FakeWorker> created = new ArrayList<>();
        CameraRegistry registry = new CameraRegistry(camera -> {
            if ("bad-create".equals(camera.id())) {
                throw new IllegalStateException("boom");
            }
            FakeWorker w = new FakeWorker(camera) {
                @Override
                public void start() {
                    if ("bad-start".equals(camera.id())) {
                        throw new IllegalStateException("cannot start");
                    }
                    super.start();
                }
            };
            created.add(w);
            return w;
        });

        registry.reconcile(List.of(
                cam("bad-create", "rtmp://x/live/1"),
                cam("bad-start", "rtmp://x/live/2"),
                cam("good", "rtmp://x/live/3")));

        assertEquals(Set.of("good"), registry.activeCameraIds());
        assertEquals(1, registry.activeCount());
    }
}
