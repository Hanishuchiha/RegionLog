package dev.regionlog.rollback;

import dev.regionlog.model.QueryFilter;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Capped thread-safe store of each sender's most recent completed rollback or restore job,
 * enabling {@code /rl undo} to execute the exact inverse operation.
 */
public final class UndoHistory {
    public static final int DEFAULT_MAX_ENTRIES = 256;

    private final int maxEntries;
    private final Map<String, LastJob> history = new ConcurrentHashMap<>();

    public UndoHistory() {
        this(DEFAULT_MAX_ENTRIES);
    }

    public UndoHistory(int maxEntries) {
        this.maxEntries = Math.max(1, maxEntries);
    }

    public record LastJob(QueryFilter filter, boolean wasRestore, long recordedAtMs) {
        /** Returns whether the undo operation should run as a restore (true) or rollback (false). */
        public boolean inverseRestore() {
            return !wasRestore;
        }
    }

    public void record(String senderKey, QueryFilter filter, boolean wasRestore) {
        if (senderKey == null || senderKey.isBlank() || filter == null) {
            return;
        }
        if (history.size() >= maxEntries && !history.containsKey(senderKey)) {
            evictOldest();
        }
        history.put(senderKey, new LastJob(filter, wasRestore, System.currentTimeMillis()));
    }

    public LastJob get(String senderKey) {
        if (senderKey == null || senderKey.isBlank()) {
            return null;
        }
        return history.get(senderKey);
    }

    public int size() {
        return history.size();
    }

    private void evictOldest() {
        String oldestKey = null;
        long oldestTs = Long.MAX_VALUE;
        for (Map.Entry<String, LastJob> entry : history.entrySet()) {
            long ts = entry.getValue().recordedAtMs();
            if (ts < oldestTs) {
                oldestTs = ts;
                oldestKey = entry.getKey();
            }
        }
        if (oldestKey != null) {
            history.remove(oldestKey);
        }
    }
}
