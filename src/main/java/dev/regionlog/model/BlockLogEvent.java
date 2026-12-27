package dev.regionlog.model;

import java.util.Objects;

/**
 * Immutable snapshot of a block state transition.
 */
public record BlockLogEvent(
        long id,
        long timestampMs,
        String actorName,
        String actorUuid,
        String worldName,
        int x,
        int y,
        int z,
        ActionType action,
        String oldMaterial,
        String oldData,
        String newMaterial,
        String newData,
        boolean rolledBack
) implements LogEvent {
    public BlockLogEvent {
        Objects.requireNonNull(actorName, "actorName");
        Objects.requireNonNull(worldName, "worldName");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(oldMaterial, "oldMaterial");
        Objects.requireNonNull(newMaterial, "newMaterial");
        if (!action.isBlockAction()) {
            throw new IllegalArgumentException("BlockLogEvent requires a block action, got " + action);
        }
    }

    public static BlockLogEvent create(
            long timestampMs,
            String actorName,
            String actorUuid,
            String worldName,
            int x,
            int y,
            int z,
            ActionType action,
            String oldMaterial,
            String oldData,
            String newMaterial,
            String newData
    ) {
        return new BlockLogEvent(
                0L, timestampMs, actorName, actorUuid, worldName,
                x, y, z, action, oldMaterial, oldData, newMaterial, newData, false
        );
    }
}
