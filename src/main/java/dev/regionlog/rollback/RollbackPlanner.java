package dev.regionlog.rollback;

import dev.regionlog.model.LogEvent;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure, testable planner that filters, orders, and groups events by chunk for
 * region-safe rollback (reverse order) or restore (forward order).
 */
public final class RollbackPlanner {

    private RollbackPlanner() {
    }

    public record ChunkKey(String worldName, int chunkX, int chunkZ) {
    }

    public record ChunkBatch(ChunkKey chunk, List<LogEvent> events) {
    }

    public record ExecutionPlan(boolean restore, List<ChunkBatch> batches, int totalEvents) {
    }

    public static ExecutionPlan plan(List<LogEvent> rawEvents, boolean restore) {
        List<LogEvent> eligible = rawEvents.stream()
                .filter(e -> restore ? e.rolledBack() : !e.rolledBack())
                .sorted(restore
                        ? Comparator.comparingLong(LogEvent::timestampMs).thenComparingLong(LogEvent::id)
                        : Comparator.comparingLong(LogEvent::timestampMs).thenComparingLong(LogEvent::id).reversed())
                .toList();

        Map<ChunkKey, List<LogEvent>> grouped = new LinkedHashMap<>();
        for (LogEvent event : eligible) {
            ChunkKey key = new ChunkKey(event.worldName(), event.chunkX(), event.chunkZ());
            grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(event);
        }

        List<ChunkBatch> batches = new ArrayList<>(grouped.size());
        for (Map.Entry<ChunkKey, List<LogEvent>> entry : grouped.entrySet()) {
            batches.add(new ChunkBatch(entry.getKey(), List.copyOf(entry.getValue())));
        }
        return new ExecutionPlan(restore, List.copyOf(batches), eligible.size());
    }
}
