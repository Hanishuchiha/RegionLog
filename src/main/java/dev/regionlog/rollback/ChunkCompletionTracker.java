package dev.regionlog.rollback;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Per-chunk reference-counted completion tracker ensuring {@code onComplete}
 * executes strictly once when every dispatched slice and cross-region task finishes,
 * even under unchecked exceptions or shutdown races.
 */
public final class ChunkCompletionTracker {
    private final AtomicInteger inFlight = new AtomicInteger(1);
    private final AtomicBoolean completed = new AtomicBoolean(false);
    private final List<Long> blockIds = Collections.synchronizedList(new ArrayList<>());
    private final List<Long> containerIds = Collections.synchronizedList(new ArrayList<>());
    private final CompletionCallback onComplete;

    @FunctionalInterface
    public interface CompletionCallback {
        void complete(List<Long> blockIds, List<Long> containerIds);
    }

    public ChunkCompletionTracker(CompletionCallback onComplete) {
        this.onComplete = onComplete;
    }

    /**
     * Must be called before dispatching each additional slice or cross-region task.
     */
    public void registerTask() {
        inFlight.incrementAndGet();
    }

    public void addBlockId(long id) {
        blockIds.add(id);
    }

    public void addContainerId(long id) {
        containerIds.add(id);
    }

    /**
     * Must be called exactly once per registered task (including the initial slice loop),
     * typically inside a {@code finally} block or when dispatch is skipped.
     */
    public void finishTask() {
        if (inFlight.decrementAndGet() == 0 && completed.compareAndSet(false, true)) {
            List<Long> blocksCopy;
            List<Long> containersCopy;
            synchronized (blockIds) {
                blocksCopy = blockIds.isEmpty() ? List.of() : List.copyOf(blockIds);
            }
            synchronized (containerIds) {
                containersCopy = containerIds.isEmpty() ? List.of() : List.copyOf(containerIds);
            }
            onComplete.complete(blocksCopy, containersCopy);
        }
    }

    public int inFlightCount() {
        return inFlight.get();
    }

    public boolean isCompleted() {
        return completed.get();
    }
}
