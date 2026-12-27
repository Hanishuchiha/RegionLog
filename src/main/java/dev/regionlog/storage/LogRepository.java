package dev.regionlog.storage;

import dev.regionlog.model.BlockLogEvent;
import dev.regionlog.model.ContainerLogEvent;
import dev.regionlog.model.LogEvent;
import dev.regionlog.model.QueryFilter;

import java.util.List;

/**
 * Backend-agnostic storage contract for RegionLog.
 * Designed so alternative backends (e.g., MySQL/MariaDB) can implement this interface
 * without changing listeners, query parsing, or rollback execution.
 */
public interface LogRepository {

    void initialize();

    /**
     * Non-blocking enqueue onto the bounded writer queue.
     *
     * @return true if accepted, false if dropped (queue full or shutting down)
     */
    boolean enqueue(LogEvent event);

    /**
     * Blocks until currently queued events and any in-flight writer batch have been flushed
     * (best effort for shutdown/tests).
     *
     * @return number of events committed during the flush
     */
    int flushNow();

    List<BlockLogEvent> queryBlocks(QueryFilter filter);

    List<ContainerLogEvent> queryContainers(QueryFilter filter);

    List<LogEvent> queryCombined(QueryFilter filter);

    void markBlocksRolledBack(List<Long> ids, boolean rolledBack);

    void markContainersRolledBack(List<Long> ids, boolean rolledBack);

    PurgeResult purgeOlderThan(long cutoffEpochMs, int batchSize);

    StorageStatus status();

    void shutdown(long drainTimeoutMs);
}
