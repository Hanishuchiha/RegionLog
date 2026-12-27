package dev.regionlog.rollback;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChunkCompletionTrackerTest {

    @Test
    void completesStrictlyOnceAcrossConcurrentCrossRegionTasks() throws InterruptedException {
        AtomicInteger completions = new AtomicInteger(0);
        AtomicReference<List<Long>> capturedBlocks = new AtomicReference<>();
        AtomicReference<List<Long>> capturedContainers = new AtomicReference<>();

        ChunkCompletionTracker tracker = new ChunkCompletionTracker((blocks, containers) -> {
            completions.incrementAndGet();
            capturedBlocks.set(blocks);
            capturedContainers.set(containers);
        });

        int workers = 8;
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(workers);
        var pool = Executors.newFixedThreadPool(workers);

        tracker.addBlockId(100L);
        for (int i = 0; i < workers; i++) {
            tracker.registerTask();
            long id = i + 1L;
            pool.submit(() -> {
                try {
                    start.await();
                    if (id % 2 == 0) {
                        tracker.addContainerId(id);
                    }
                    // Simulate mixed success/failure path; finally always calls finishTask()
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                } finally {
                    tracker.finishTask();
                    done.countDown();
                }
            });
        }

        // Release initial slice loop before workers finish
        tracker.finishTask();
        assertFalse(tracker.isCompleted());
        assertEquals(0, completions.get());

        start.countDown();
        assertTrue(done.await(5, TimeUnit.SECONDS));
        pool.shutdown();

        assertTrue(tracker.isCompleted());
        assertEquals(1, completions.get());
        assertEquals(List.of(100L), capturedBlocks.get());
        assertEquals(4, capturedContainers.get().size());
    }

    @Test
    void completesOnShutdownSkipAndIgnoresDuplicateFinish() {
        AtomicInteger completions = new AtomicInteger(0);
        ChunkCompletionTracker tracker = new ChunkCompletionTracker((b, c) -> completions.incrementAndGet());

        tracker.finishTask();
        assertTrue(tracker.isCompleted());
        assertEquals(1, completions.get());

        // Calling finishTask again never double-completes
        tracker.finishTask();
        assertEquals(1, completions.get());
    }
}
