package dev.regionlog.storage;

/**
 * Outcome summary of a chunked retention purge operation.
 */
public record PurgeResult(
        long blockRowsDeleted,
        long containerRowsDeleted,
        int batchesExecuted
) {
    public long totalDeleted() {
        return blockRowsDeleted + containerRowsDeleted;
    }
}
