package dev.regionlog.storage;

/**
 * Snapshot of storage health and backpressure metrics for {@code /rl status}.
 */
public record StorageStatus(
        long dbSizeBytes,
        long walSizeBytes,
        String journalMode,
        int schemaVersion,
        int queueDepth,
        int queueCapacity,
        long droppedEvents,
        long blockRows,
        long containerRows
) {
}
